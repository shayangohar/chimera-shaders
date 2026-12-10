// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.util.List;

import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * The game's frames as Streamline follows them: Reflex's wait and markers around each, the frame's inputs, and
 * generation switched on for a frame that has inputs and off for one that hasn't, such as a menu's.
 */
final class GenerationFrames {
    /** Streamline's per-frame calls; each int is an sl::Result. */
    interface Calls {
        long frameToken(int index);

        int reflexSleep(long token);

        int marker(int marker, long token);

        int setConstants(long token, Streamline.Constants frame);

        int tag(long token, long command, List<Streamline.Tag> tags);

        int generation(int mode, int framesToGenerate);

        Streamline.GenerationState generationState();
    }

    private enum Stage { IDLE, SIMULATING, RENDERING }

    private final Calls calls;
    private int frame;
    private long token;
    private Stage stage = Stage.IDLE;
    /** Whether this frame's inputs reached Streamline. */
    private boolean inputs;
    /** The frames generated for each drawn one now; none while off. */
    private int generating;
    /** The frames Streamline showed for the last drawn one. */
    private int shown = 1;
    /** The most frames the GPU generates for each drawn one, once Streamline has said. */
    private int maxGenerated = 1;
    private boolean maxKnown;

    GenerationFrames(Calls calls) {
        this.calls = calls;
    }

    /** The start of the game's frame: Reflex's wait, then the simulation. */
    void start() {
        token = calls.frameToken(++frame);
        inputs = false;
        stage = Stage.IDLE;
        if (token == NULL) return;
        calls.reflexSleep(token);
        calls.marker(Streamline.MARKER_SIMULATION_START, token);
        stage = Stage.SIMULATING;
    }

    /** The game's ticks are done and its drawing starts. */
    void renderStart() {
        if (stage != Stage.SIMULATING) return;
        calls.marker(Streamline.MARKER_SIMULATION_END, token);
        calls.marker(Streamline.MARKER_RENDER_SUBMIT_START, token);
        stage = Stage.RENDERING;
    }

    /** Whether this frame, now drawing, still lacks its inputs. */
    boolean wantsInputs() {
        return stage == Stage.RENDERING && !inputs;
    }

    /**
     * The frame's camera and images, once a frame, while {@code command} records it; the sl::Result. Streamline
     * takes constants only once a frame.
     */
    int inputs(long command, Streamline.Constants constants, List<Streamline.Tag> tags) {
        if (!wantsInputs()) return Streamline.OK;
        int result = calls.setConstants(token, constants);
        if (result == Streamline.OK) result = calls.tag(token, command, tags);
        inputs = result == Streamline.OK;
        return result;
    }

    /** One more image for a frame whose inputs already went, made once the frame was drawn; the sl::Result. */
    int tagLate(long command, Streamline.Tag tag) {
        return inputs ? calls.tag(token, command, List.of(tag)) : Streamline.OK;
    }

    /**
     * Before the frame is presented: its last markers, and generation following {@code wanted}, the frames to
     * generate for a frame with inputs. A present outside the game's loop gets a frame of its own. Returns the
     * sl::Result of the options, the one call here whose failure matters.
     */
    int beforePresent(int wanted) {
        if (stage == Stage.IDLE) start();
        renderStart();
        int result = follow(inputs ? Math.clamp(wanted, 0, maxGenerated) : 0);
        if (token != NULL) {
            calls.marker(Streamline.MARKER_RENDER_SUBMIT_END, token);
            calls.marker(Streamline.MARKER_PRESENT_START, token);
        }
        return result;
    }

    private int follow(int wanted) {
        if (wanted == generating) return Streamline.OK;
        int result = calls.generation(wanted > 0 ? Streamline.GENERATION_ON : Streamline.GENERATION_OFF,
                Math.max(1, wanted));
        if (result == Streamline.OK) generating = wanted;
        return result;
    }

    /**
     * After the present returned: the last marker, and Streamline's status while frames generate; zero is fine,
     * and so is a state Streamline won't give.
     */
    int afterPresent() {
        if (token != NULL) calls.marker(Streamline.MARKER_PRESENT_END, token);
        stage = Stage.IDLE;
        if (generating == 0) return 0;
        Streamline.GenerationState state = calls.generationState();
        if (state == null) return 0;
        learn(state);
        shown = Math.max(1, state.framesPresented());
        return state.status();
    }

    /**
     * Switches generation off, where it is on, ahead of a swapchain's end or the plugin's unloading; the next
     * frame with inputs switches it on again. Options reach only a loaded plugin, and only while frames generate
     * is one loaded.
     */
    void stop() {
        if (generating > 0) calls.generation(Streamline.GENERATION_OFF, 1);
        generating = 0;
        shown = 1;
    }

    /** The frames generated for each drawn one now; none while off. */
    int generating() {
        return generating;
    }

    /** The frames shown for each drawn one now. */
    int shown() {
        return generating > 0 ? shown : 1;
    }

    int maxGenerated() {
        return maxGenerated;
    }

    /** Whether Streamline has said how many frames it generates. */
    boolean maxKnown() {
        return maxKnown;
    }

    /** Asks Streamline how many frames this GPU generates, which it knows once its plugin is on the device. */
    void learnMax() {
        Streamline.GenerationState state = calls.generationState();
        if (state != null) learn(state);
    }

    /** A state without a count says nothing of the GPU. */
    private void learn(Streamline.GenerationState state) {
        if (state.maxFramesToGenerate() <= 0) return;
        maxGenerated = state.maxFramesToGenerate();
        maxKnown = true;
    }
}
