// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/**
 * The start mark around one vendor's frame generation: held from its start until its first present, and from the first
 * request for generated frames until one shows. Streamline starts with the game; AMD's library with the swapchain that
 * first wants it, and until then nothing of AMD's runs that a crash could be laid to.
 */
public final class GenerationMark {
    private final StartGuard guard;
    /** Whether what the mark guards has presented a frame, and a generated one. */
    private boolean presented;
    private boolean generated;

    private GenerationMark(StartGuard guard, boolean presented) {
        this.guard = guard;
        this.presented = presented;
    }

    /** For a library that starts now, with {@code guard}'s mark held. */
    static GenerationMark held(StartGuard guard) {
        return new GenerationMark(guard, false);
    }

    /** For a library that starts later or never. */
    static GenerationMark idle(StartGuard guard) {
        return new GenerationMark(guard, true);
    }

    /** A swapchain stands: the vendor's, or with {@code vendors} false the game's own, which runs none of its code. */
    void swapchainMade(boolean vendors) {
        if (!vendors) end();
    }

    /** The vendor's {@code part} is about to run {@code version}, which is marked until it has shown its frames. */
    void starts(String part, String version) {
        if (!guard.start(part, version)) return;
        presented = false;
        generated = false;
    }

    /** Before a present, with generated frames {@code asked} for or not. */
    void presents(boolean asked) {
        guard.follow(risky(presented, asked, generated));
    }

    /** After it: whether the window took it, and whether the vendor's first generated frames came with it. */
    boolean presented(boolean shown, boolean asked, boolean showsGenerated) {
        if (shown) presented = true;
        boolean first = shown && showsGenerated && !generated;
        if (first) {
            generated = true;
            guard.prove();
        }
        guard.follow(risky(presented, asked, generated));
        return first;
    }

    /** Whether a crash now would be the vendor's: before its first present, or its first generated frame. */
    static boolean risky(boolean presented, boolean asked, boolean generated) {
        return !presented || asked && !generated;
    }

    /** The vendor's library runs nothing more, or never began. */
    public void end() {
        guard.follow(false);
        presented = true;
    }
}
