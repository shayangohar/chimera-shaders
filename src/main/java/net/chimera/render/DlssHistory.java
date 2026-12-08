// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * When DLSS drops its history: a new DLSS instance, a frame it skipped, a cut in what the camera sees, or no
 * motion vectors to carry it.
 */
final class DlssHistory {
    /** A longer camera move in one frame is a cut: a teleport, a respawn, a jump to another player's view. */
    static final double CUT_DISTANCE = 4.0;

    private long lastFrame = Long.MIN_VALUE;
    private int epoch;
    private boolean thirdPerson;

    /**
     * Whether DLSS starts afresh on world frame {@code frame}, given a new instance, the camera's history epoch,
     * the view, how far the camera moved, and whether the motion pass ran; call once for each frame DLSS upscales.
     */
    boolean restarts(long frame, boolean newInstance, int epoch, boolean thirdPerson, double cameraStep,
                     boolean motion) {
        // without motion vectors every move would smear history across the image
        boolean restart = newInstance || frame != lastFrame + 1 || epoch != this.epoch
                || thirdPerson != this.thirdPerson || cameraStep > CUT_DISTANCE || !motion;
        this.lastFrame = frame;
        this.epoch = epoch;
        this.thirdPerson = thirdPerson;
        return restart;
    }
}
