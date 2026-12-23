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

import org.apache.cxf.jaxrs.utils.JAXRSUtils;
import org.eclipse.jetty.ee11.servlet.ServletContextRequest;
import org.eclipse.jetty.server.Request;

/** Something to do when the current request is over, whatever became of its response. */
public final class RequestCompletion {

    private RequestCompletion() {
    }

    /** False when there is no Jetty request to hang it on: the caller then sees to it itself. */
    public static boolean run(Runnable task) {
        ServletContextRequest request = JettyRequests.of(JAXRSUtils.getCurrentMessage());
        if (request == null) {
            return false;
        }
        Request.addCompletionListener(request, failure -> task.run());
        return true;
    }
}
