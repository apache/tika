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
package org.apache.tika.fuzzing;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.xml.sax.SAXException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.RecursiveParserWrapper;
import org.apache.tika.sax.BasicContentHandlerFactory;
import org.apache.tika.sax.RecursiveParserWrapperHandler;
import org.apache.tika.utils.SuppressForbidden;

/**
 * Runs one parse the way every fuzz target does. Findings are Errors (OOM, stack overflow),
 * hangs, over-allocation, and anything not a TikaException/IOException/SAXException.
 * <ul>
 *   <li>{@code tika.fuzz.timeout}: seconds per parse (default 60); a hang is reported with
 *   the stuck thread's stack</li>
 *   <li>{@code tika.fuzz.maxAllocMb}: bytes allocated by the parsing thread (off by
 *   default); catches eager allocation from a declared size, which some libraries hide
 *   by turning the OutOfMemoryError into an EOF</li>
 *   <li>{@code tika.fuzz.strict=true}: a parser RuntimeException that CompositeParser
 *   wrapped in a TikaException is a finding too</li>
 * </ul>
 */
// per-thread allocation counting is HotSpot-only; this is test code
@SuppressForbidden
final class FuzzHarness {

    static final long TIMEOUT_SECONDS = Long.getLong("tika.fuzz.timeout", 60);
    static final long MAX_ALLOC_BYTES = Long.getLong("tika.fuzz.maxAllocMb", 0) * 1024 * 1024;
    static final boolean STRICT = Boolean.getBoolean("tika.fuzz.strict");

    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    /** Targets whose first run, which pays for class loading and model setup, is done. */
    private static final Set<Object> WARMED = ConcurrentHashMap.newKeySet();

    private static ExecutorService worker;
    private static volatile Thread workerThread;

    private FuzzHarness() {
    }

    /** Parses with {@code parser} and its embedded documents, recursively. */
    static void parse(Parser parser, TikaInputStream tis) throws Exception {
        parse(parser, tis, TIMEOUT_SECONDS, MAX_ALLOC_BYTES);
    }

    /** As {@link #parse(Parser, TikaInputStream)}, with explicit limits; 0 turns a limit off. */
    static void parse(Parser parser, TikaInputStream tis, long timeoutSeconds,
                      long maxAllocBytes) throws Exception {
        Parser wrapped = new RecursiveParserWrapper(parser);
        runWarm(parser.getClass(), () -> parseInline(wrapped, tis), timeoutSeconds, maxAllocBytes);
    }

    /** As {@link #run}, without the allocation limit the first time {@code key} runs. */
    static void runWarm(Object key, Body body, long timeoutSeconds, long maxAllocBytes)
            throws Exception {
        run(body, timeoutSeconds, WARMED.add(key) ? 0 : maxAllocBytes);
    }

    interface Body {
        void run() throws Exception;
    }

    // A JUnit timeout would also cap a whole fuzzing session, so each parse is timed here.
    static synchronized void run(Body body, long timeoutSeconds, long maxAllocBytes)
            throws Exception {
        if (worker == null) {
            worker = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "tika-fuzz-parse");
                t.setDaemon(true);
                workerThread = t;
                return t;
            });
        }
        Future<Void> f = worker.submit(() -> {
            long before = THREADS.getCurrentThreadAllocatedBytes();
            body.run();
            long allocated = THREADS.getCurrentThreadAllocatedBytes() - before;
            if (maxAllocBytes > 0 && allocated > maxAllocBytes) {
                throw new AssertionError("parse allocated " + (allocated >> 20) + " MB, over "
                        + (maxAllocBytes >> 20) + " MB");
            }
            return null;
        });
        try {
            f.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // a spinning parse ignores interrupts; abandon its thread
            Thread stuck = workerThread;
            worker = null;
            AssertionError hang = new AssertionError(
                    "parse did not finish in " + timeoutSeconds + " s");
            hang.setStackTrace(stuck.getStackTrace());
            throw hang;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error err) {
                throw err;
            }
            throw (Exception) e.getCause();
        }
    }

    private static void parseInline(Parser parser, TikaInputStream tis) throws Exception {
        RecursiveParserWrapperHandler handler = new RecursiveParserWrapperHandler(
                new BasicContentHandlerFactory(BasicContentHandlerFactory.HANDLER_TYPE.TEXT, -1));
        try {
            parser.parse(tis, handler, new Metadata(), new ParseContext());
        } catch (TikaException e) {
            if (STRICT && e.getCause() instanceof RuntimeException) {
                throw e;
            }
        } catch (IOException | SAXException e) {
            // expected on malformed input
        }
    }
}
