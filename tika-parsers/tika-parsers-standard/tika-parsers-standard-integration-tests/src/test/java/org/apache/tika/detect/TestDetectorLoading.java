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
package org.apache.tika.detect;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import org.apache.tika.config.loader.TikaLoader;

public class TestDetectorLoading {


    @Test
    public void testBasic() throws Exception {
        //integration test - detectors should be sorted alphabetically by class name
        Detector detector = TikaLoader.loadDefault().loadDetectors();
        List<Detector> detectors = ((CompositeDetector) detector).getDetectors();
        assertEquals(11, detectors.size());
        // Sorted alphabetically by full class name (all are org.apache.tika.*)
        assertEquals("org.apache.tika.detect.apple.BPListDetector", detectors.get(0).getClass().getName());
        assertEquals("org.apache.tika.detect.blender.BlenderDetector", detectors.get(1).getClass().getName());
        assertEquals("org.apache.tika.detect.comicbook.ComicBookDetector",
                detectors.get(2).getClass().getName());
        assertEquals("org.apache.tika.detect.gzip.GZipSpecializationDetector",
                detectors.get(3).getClass().getName());
        assertEquals("org.apache.tika.detect.image.RawTiffDetector", detectors.get(4).getClass().getName());
        assertEquals("org.apache.tika.detect.json.JsonDetector", detectors.get(5).getClass().getName());
        assertEquals("org.apache.tika.detect.microsoft.POIFSContainerDetector",
                detectors.get(6).getClass().getName());
        assertEquals("org.apache.tika.detect.mkv.MatroskaDetector", detectors.get(7).getClass().getName());
        assertEquals("org.apache.tika.detect.ogg.OggDetector", detectors.get(8).getClass().getName());
        assertEquals("org.apache.tika.detect.ole.MiscOLEDetector", detectors.get(9).getClass().getName());
        assertEquals("org.apache.tika.detect.zip.DefaultZipContainerDetector",
                detectors.get(10).getClass().getName());
    }
}
