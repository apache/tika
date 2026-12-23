/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tika.server.core;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import jakarta.ws.rs.ext.WriterInterceptor;
import jakarta.ws.rs.ext.WriterInterceptorContext;
import org.apache.cxf.jaxrs.utils.JAXRSUtils;
import org.apache.cxf.message.Message;
import org.apache.cxf.transport.http.AbstractHTTPDestination;
import org.eclipse.jetty.ee11.servlet.ServletContextRequest;
import org.eclipse.jetty.io.EofException;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.util.thread.Scheduler;

/**
 * Aborts a response still being written {@code maxResponseWriteMillis} after it is committed;
 * the idle timeout alone resets on every trickle a slow reader accepts.
 * <p>
 * A timer, not a check between writes: one blocking write to a client that accepts a byte at
 * a time can otherwise outlast the deadline indefinitely. From commit, not the first write:
 * CXF drains the unread request body inside that write, which the read deadline bounds.
 * Aborted, not closed: closing would end a chunked body cleanly, passing a truncated document
 * off as complete.
 * <p>
 * Also where a client that went away mid-response, or stopped reading until the idle timeout
 * closed the connection, ends: one {@link TransferLimitLog} line instead of CXF's error, a
 * mapped 500 nobody reads, and their stack traces.
 */
@Provider
public class ResponseWriteDeadlineInterceptor implements WriterInterceptor {

    /** Reasons a response was cut off, as {@code cutOff} is told them. */
    public static final String WRITE_TIMEOUT = "write_timeout";
    public static final String CLIENT_GONE = "client_gone";
    public static final String IDLE_TIMEOUT = "idle_timeout";

    private final long maxResponseWriteMillis;
    private final Consumer<String> cutOff;

    /**
     * @param maxResponseWriteMillis how long writing a response body may take; negative disables it
     */
    public ResponseWriteDeadlineInterceptor(long maxResponseWriteMillis) {
        this(maxResponseWriteMillis, null);
    }

    /**
     * @param cutOff told the reason each time a response is cut off; may be null
     */
    public ResponseWriteDeadlineInterceptor(long maxResponseWriteMillis, Consumer<String> cutOff) {
        this.maxResponseWriteMillis = maxResponseWriteMillis;
        this.cutOff = cutOff == null ? reason -> { } : cutOff;
    }

    @Override
    public void aroundWriteTo(WriterInterceptorContext context) throws IOException {
        Message message = JAXRSUtils.getCurrentMessage();
        ServletContextRequest request = JettyRequests.of(message);
        Message inMessage = message == null || message.getExchange() == null
                ? null : message.getExchange().getInMessage();
        DeadlineOutputStream out;
        // without a Jetty connection there is nothing to abort; on HTTP/2 the abort would end
        // every stream on the connection (see allowHttp2)
        if (maxResponseWriteMillis >= 0 && request != null
                && request.getConnectionMetaData().getHttpVersion().getVersion() < 20) {
            BooleanSupplier committed = inMessage.get(AbstractHTTPDestination.HTTP_RESPONSE)
                    instanceof HttpServletResponse response ? response::isCommitted : () -> true;
            DeadlineOutputStream deadline = new DeadlineOutputStream(context.getOutputStream(),
                    maxResponseWriteMillis, request.getComponents().getScheduler(), committed,
                    () -> request.getConnectionMetaData().getConnection().getEndPoint()
                            .close(new ResponseWriteTimeoutException("maxResponseWriteMillis exceeded")),
                    inMessage);
            Request.addCompletionListener(request, failure -> deadline.complete());
            out = deadline;
        } else {
            out = new DeadlineOutputStream(context.getOutputStream(), inMessage);
        }
        out.cutOff = cutOff;
        context.setOutputStream(out);
        // CXF closes the message's stream after the writer; ours skips that once aborted
        if (message != null && message.getContent(OutputStream.class) == out.getDelegate()) {
            message.setContent(OutputStream.class, out);
        }
        try {
            context.proceed();
        } catch (IOException e) {
            // logged where it happened, and the connection is gone; CXF would log it again as an error
            if (!out.isAborted() && !out.isClientGone()) {
                throw e;
            }
        }
    }

    /**
     * From the first write, waits for the response to commit, then arms the deadline. The
     * timer and the request's completion race to end it, and exactly one wins: once completed
     * it never aborts; once aborted, writes fail and flush and close do nothing. A connection
     * the client closed, or Jetty closed as idle, is logged once, and flush and close do
     * nothing after it.
     */
    static final class DeadlineOutputStream extends FilterOutputStream {

        // how often to look for the commit; the deadline may start this much late
        private static final long COMMIT_POLL_MILLIS = 1000;

        private static final int WRITING = 0;
        private static final int DONE = 1;
        private static final int ABORTED = 2;
        private static final String CUT_OFF = DeadlineOutputStream.class.getName() + ".cutOff";

        private final long maxWriteMillis;
        private final Scheduler scheduler;
        private final BooleanSupplier committed;
        private final Runnable abort;
        private final Message request;
        private final AtomicInteger state = new AtomicInteger(WRITING);
        private volatile Scheduler.Task timer;
        private volatile boolean clientGone;
        volatile Consumer<String> cutOff = reason -> { };

        /**
         * @param abort closes the connection under any blocked write
         * @param request the inbound message, for the log line the timer thread writes
         */
        DeadlineOutputStream(OutputStream out, long maxWriteMillis, Scheduler scheduler,
                             BooleanSupplier committed, Runnable abort, Message request) {
            super(out);
            this.maxWriteMillis = maxWriteMillis;
            this.scheduler = scheduler;
            this.committed = committed;
            this.abort = abort;
            this.request = request;
        }

        /** No deadline: only a client going away is handled. */
        DeadlineOutputStream(OutputStream out, Message request) {
            this(out, -1, null, () -> true, () -> { }, request);
        }

        private OutputStream getDelegate() {
            return out;
        }

        @Override
        public void write(int b) throws IOException {
            start();
            try {
                out.write(b);
            } catch (IOException e) {
                throw timedOutOr(e);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            start();
            try {
                out.write(b, off, len);
            } catch (IOException e) {
                throw timedOutOr(e);
            }
        }

        @Override
        public void flush() throws IOException {
            if (state.get() == ABORTED || clientGone) {
                return;
            }
            try {
                out.flush();
            } catch (IOException e) {
                IOException failure = timedOutOr(e);
                if (!clientGone) {
                    throw failure;
                }
            }
        }

        @Override
        public void close() throws IOException {
            if (state.get() == ABORTED || clientGone) {
                return;
            }
            try {
                out.close();
            } catch (IOException e) {
                // aborted, or the client left, during the final flush: already logged
                timedOutOr(e);
                if (state.get() != ABORTED && !clientGone) {
                    throw e;
                }
            }
        }

        boolean isClientGone() {
            return clientGone;
        }

        boolean isAborted() {
            return state.get() == ABORTED;
        }

        void complete() {
            if (state.compareAndSet(WRITING, DONE)) {
                Scheduler.Task t = timer;
                if (t != null) {
                    t.cancel();
                }
            }
        }

        private void start() throws IOException {
            if (state.get() == ABORTED) {
                throw timeout();
            }
            if (scheduler != null && timer == null && state.get() == WRITING) {
                awaitCommit();
            }
        }

        private void awaitCommit() {
            if (state.get() != WRITING) {
                return;
            }
            // a task scheduled after complete() cancels the old one is harmless: expire() CAS-fails
            timer = committed.getAsBoolean()
                    ? scheduler.schedule(this::expire, maxWriteMillis, TimeUnit.MILLISECONDS)
                    : scheduler.schedule(this::awaitCommit, Math.min(COMMIT_POLL_MILLIS, maxWriteMillis),
                            TimeUnit.MILLISECONDS);
        }

        private void expire() {
            if (state.compareAndSet(WRITING, ABORTED)) {
                cutOff(WRITE_TIMEOUT, timeout().getMessage());
                abort.run();
            }
        }

        /** The timeout if the timer aborted the write; else {@code e}, noted if the connection is gone. */
        private IOException timedOutOr(IOException e) {
            if (state.get() == ABORTED) {
                return timeout();
            }
            String reason = clientGone ? null : goneReason(e);
            if (reason != null) {
                clientGone = true;
                complete();
                cutOff(reason, CLIENT_GONE.equals(reason)
                        ? "client closed the connection before the response was written"
                        : "idle timeout: the client stopped reading the response");
            }
            return e;
        }

        /** Once per request: CXF writes a mapped error through a second stream of ours. */
        private void cutOff(String reason, String line) {
            if (request != null && request.getExchange() != null
                    && request.getExchange().put(CUT_OFF, reason) != null) {
                return;
            }
            TransferLimitLog.log(request, line);
            cutOff.accept(reason);
        }

        /** How Jetty reports a peer that reset or closed the connection, and its own idle timeout. */
        private static String goneReason(Throwable t) {
            for (int depth = 0; t != null && depth < 10; t = t.getCause(), depth++) {
                if (t instanceof EofException) {
                    return CLIENT_GONE;
                }
                if (t instanceof TimeoutException) {
                    return IDLE_TIMEOUT;
                }
            }
            return null;
        }

        private ResponseWriteTimeoutException timeout() {
            return new ResponseWriteTimeoutException(
                    "Response not written within maxResponseWriteMillis (" + maxWriteMillis + " ms)");
        }
    }

    /** Distinct type so its mapper, not the catch-all, handles it. */
    public static final class ResponseWriteTimeoutException extends IOException {
        ResponseWriteTimeoutException(String message) {
            super(message);
        }
    }

    /** Entity-less: the connection is gone, so CXF has nothing to write; the timer already logged it. */
    @Provider
    public static final class ResponseWriteTimeoutExceptionMapper
            implements ExceptionMapper<ResponseWriteTimeoutException> {
        @Override
        public Response toResponse(ResponseWriteTimeoutException e) {
            return Response.status(Response.Status.REQUEST_TIMEOUT).build();
        }
    }
}
