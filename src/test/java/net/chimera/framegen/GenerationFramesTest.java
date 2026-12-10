// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerationFramesTest {
    private static final Streamline.Constants CAMERA = null;
    private static final List<Streamline.Tag> IMAGES = List.of();

    /** Streamline's calls in the order they came. */
    private static final class Recorded implements GenerationFrames.Calls {
        final List<String> calls = new ArrayList<>();
        long token = 0x10;
        int optionsResult = Streamline.OK;
        int inputsResult = Streamline.OK;
        int status;
        int most = 5;

        @Override
        public long frameToken(int index) {
            calls.add("token " + index);
            return token;
        }

        @Override
        public int reflexSleep(long frame) {
            calls.add("sleep");
            return Streamline.OK;
        }

        @Override
        public int marker(int marker, long frame) {
            calls.add("marker " + marker);
            return Streamline.OK;
        }

        @Override
        public int setConstants(long frame, Streamline.Constants constants) {
            calls.add("constants");
            return inputsResult;
        }

        @Override
        public int tag(long frame, long command, List<Streamline.Tag> tags) {
            calls.add("tags");
            return Streamline.OK;
        }

        @Override
        public int generation(int mode, int framesToGenerate) {
            calls.add(mode == Streamline.GENERATION_ON ? "on " + framesToGenerate : "off");
            return optionsResult;
        }

        @Override
        public Streamline.GenerationState generationState() {
            calls.add("state");
            return new Streamline.GenerationState(status, 100, 2, most, 0);
        }

        List<String> taken() {
            List<String> taken = List.copyOf(calls);
            calls.clear();
            return taken;
        }
    }

    /** A frame the game drew the world in, wanting {@code wanted} generated frames. */
    private static int worldFrame(GenerationFrames frames, int wanted) {
        frames.start();
        frames.renderStart();
        frames.inputs(1, CAMERA, IMAGES);
        int result = frames.beforePresent(wanted);
        frames.afterPresent();
        return result;
    }

    private static void menuFrame(GenerationFrames frames, int wanted) {
        frames.start();
        frames.renderStart();
        frames.beforePresent(wanted);
        frames.afterPresent();
    }

    /** Streamline knows what the GPU makes before a frame has generated, so the first one asks for all of them. */
    @Test
    void theMostFramesAreKnownBeforeAnyGenerate() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        assertFalse(frames.maxKnown());
        assertEquals(1, frames.maxGenerated());
        frames.learnMax();
        assertTrue(frames.maxKnown());
        assertEquals(5, frames.maxGenerated());
        streamline.taken();
        worldFrame(frames, 3);
        assertTrue(streamline.calls.contains("on 3"), "the first frame asks for three: " + streamline.calls);
    }

    @Test
    void aStateWithoutACountLeavesTheMostUnknown() {
        Recorded streamline = new Recorded();
        streamline.most = 0;
        GenerationFrames frames = new GenerationFrames(streamline);
        frames.learnMax();
        assertFalse(frames.maxKnown());
        assertEquals(1, frames.maxGenerated());
    }

    /** The interface's mask, made once the frame is drawn, goes only with a frame whose inputs went. */
    @Test
    void aLateImageGoesOnlyWithAFramesInputs() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        Streamline.Tag mask = new Streamline.Tag(Streamline.BUFFER_UI_ALPHA, null, 4, 4);
        frames.start();
        frames.renderStart();
        streamline.taken();
        assertEquals(Streamline.OK, frames.tagLate(1, mask));
        assertEquals(List.of(), streamline.calls, "a frame under a menu has no inputs, so no mask");
        frames.inputs(1, CAMERA, IMAGES);
        streamline.taken();
        assertEquals(Streamline.OK, frames.tagLate(1, mask));
        assertEquals(List.of("tags"), streamline.calls);
    }

    @Test
    void aFrameRunsInReflexsOrder() {
        Recorded streamline = new Recorded();
        worldFrame(new GenerationFrames(streamline), 1);
        assertEquals(List.of("token 1", "sleep", "marker 0", "marker 1", "marker 2", "constants", "tags", "on 1",
                "marker 3", "marker 4", "marker 5", "state"), streamline.calls);
    }

    @Test
    void optionsAreSetOnlyWhenTheyChange() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        worldFrame(frames, 1);
        streamline.calls.clear();
        worldFrame(frames, 1);
        assertFalse(streamline.calls.contains("on 1"), streamline.calls.toString());
        assertEquals(1, frames.generating());
        assertEquals(2, frames.shown());
    }

    @Test
    void aFrameWithoutInputsGeneratesNothing() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        worldFrame(frames, 1);
        streamline.calls.clear();
        menuFrame(frames, 1);
        assertEquals(List.of("token 2", "sleep", "marker 0", "marker 1", "marker 2", "off", "marker 3", "marker 4",
                "marker 5"), streamline.taken(), "off before the menu's frame is presented, and no state asked");
        assertEquals(1, frames.shown());
        worldFrame(frames, 1);
        assertTrue(streamline.calls.contains("on 1"), "and on again with the world");
    }

    @Test
    void inputsAreTakenOnceAFrameAndOnlyWhileDrawing() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        frames.start();
        assertFalse(frames.wantsInputs(), "the ticks still run");
        frames.inputs(1, CAMERA, IMAGES);
        frames.renderStart();
        assertTrue(frames.wantsInputs());
        frames.inputs(1, CAMERA, IMAGES);
        assertFalse(frames.wantsInputs());
        frames.inputs(1, CAMERA, IMAGES);
        assertEquals(1, streamline.calls.stream().filter("constants"::equals).count());
    }

    @Test
    void inputsStreamlineRefusesAreNoInputs() {
        Recorded streamline = new Recorded();
        streamline.inputsResult = 26;
        GenerationFrames frames = new GenerationFrames(streamline);
        frames.start();
        frames.renderStart();
        assertEquals(26, frames.inputs(1, CAMERA, IMAGES));
        frames.beforePresent(1);
        assertFalse(streamline.calls.contains("on 1"));
        assertFalse(streamline.calls.contains("tags"));
    }

    @Test
    void aPresentOutsideTheGamesLoopGetsAFrameOfItsOwn() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        frames.beforePresent(1);
        frames.afterPresent();
        frames.beforePresent(1);
        frames.afterPresent();
        assertEquals(List.of("token 1", "sleep", "marker 0", "marker 1", "marker 2", "marker 3", "marker 4",
                "marker 5", "token 2", "sleep", "marker 0", "marker 1", "marker 2", "marker 3", "marker 4",
                "marker 5"), streamline.calls);
    }

    @Test
    void moreFramesGenerateOnlyOnceTheGpuSaysItMakesThem() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        worldFrame(frames, 3);
        assertTrue(streamline.taken().contains("on 1"), "until Streamline says, one frame, which every GPU makes");
        assertEquals(5, frames.maxGenerated());
        worldFrame(frames, 3);
        assertTrue(streamline.taken().contains("on 3"));
        worldFrame(frames, 9);
        assertTrue(streamline.taken().contains("on 5"), "never more than the GPU makes");
    }

    @Test
    void withoutATokenTheFrameHasNoMarkersAndNoInputs() {
        Recorded streamline = new Recorded();
        streamline.token = 0;
        GenerationFrames frames = new GenerationFrames(streamline);
        frames.start();
        frames.renderStart();
        assertFalse(frames.wantsInputs());
        frames.beforePresent(1);
        frames.afterPresent();
        assertTrue(streamline.calls.stream().noneMatch(call -> call.startsWith("marker") || call.equals("on 1")),
                streamline.calls.toString());
    }

    @Test
    void failedOptionsAreReportedAndLeaveGenerationAsItWas() {
        Recorded streamline = new Recorded();
        streamline.optionsResult = 31;
        GenerationFrames frames = new GenerationFrames(streamline);
        assertEquals(31, worldFrame(frames, 1));
        assertEquals(0, frames.generating());
    }

    @Test
    void streamlinesStatusComesBackAfterThePresent() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        worldFrame(frames, 1);
        streamline.status = 2;
        frames.start();
        frames.renderStart();
        frames.inputs(1, CAMERA, IMAGES);
        frames.beforePresent(1);
        assertEquals(2, frames.afterPresent());
    }

    @Test
    void generationStopsAndComesBackWithTheNextWorldFrame() {
        Recorded streamline = new Recorded();
        GenerationFrames frames = new GenerationFrames(streamline);
        worldFrame(frames, 1);
        streamline.calls.clear();
        frames.stop();
        assertEquals(List.of("off"), streamline.taken());
        frames.stop();
        assertEquals(List.of(), streamline.calls, "nothing to stop");
        assertEquals(0, frames.generating());
        worldFrame(frames, 1);
        assertTrue(streamline.calls.contains("on 1"), "a resize's stop lasts only until the world draws again");
    }
}
