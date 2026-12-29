// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;

/**
 * What a feature needs of the game's device, asked for whether the feature is on or not, so that it turns on without a
 * restart. A card whose driver refused it or closed the game over it isn't asked again, until its driver changes or
 * the player picks the feature anew, which has the next start ask once more.
 */
public final class OptionalPart {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");

    /** NEXT_START is for a part that stands a chance then, though this device was made without it. */
    private enum State { NEXT_START, ON, REFUSED }

    private final DriverRefusals refusals;
    private final GraphicsCard card;
    /** The settings that would use it now. */
    private final Set<String> wanting = new HashSet<>();
    private State state = State.NEXT_START;
    /** Whether the card is down as refused for as long as something may still go wrong. */
    private boolean noted;
    /** Whether the next start asks only because the player picked the feature anew. */
    private boolean pickedAnew;

    public OptionalPart(DriverRefusals refusals, GraphicsCard card) {
        this.refusals = refusals;
        this.card = card;
    }

    /**
     * Whether to put it on the request; the card is down as refused from here until {@link #held}. A start that is to
     * be {@code plain}, as after a crash, asks only for who wants it.
     */
    public boolean ask(boolean plain) {
        if (refusals.holds(card)) {
            LOGGER.warn("[chimera] {} says the graphics driver refused a device with it or closed the game over it: not"
                    + " asked again until the feature is applied anew", refusals);
            state = State.REFUSED;
            return false;
        }
        if (plain && wanting.isEmpty()) return false;
        // where a crash can't be written down it would come at every start, so only a player who wants it is asked for
        noted = refusals.add(card);
        if (!noted && wanting.isEmpty()) return false;
        state = State.ON;
        return true;
    }

    /** The driver made no device with it, and it is off the request. */
    public void refused() {
        state = State.REFUSED;
    }

    /** A device stands without it, though the driver refused another part: it can be asked for alone next time. */
    public void cleared() {
        refusals.remove(card);
        state = State.NEXT_START;
    }

    /** The driver has done all it was asked for with it; told again, it crosses out a card that wouldn't go. */
    public void held() {
        if (noted) noted = !refusals.remove(card);
    }

    /** The driver is about to meet it in a new place, until {@link #held}. */
    public void watch() {
        noted = refusals.add(card);
    }

    /** The player has applied another choice for the setting {@code by}, which picks the feature anew if it uses it. */
    public void picked(String by, boolean uses) {
        wanted(by, false);
        wanted(by, uses);
    }

    /** Whether the setting {@code by} would use it, as saved or as the player changes it. */
    public void wanted(String by, boolean now) {
        if (now ? !wanting.add(by) : !wanting.remove(by)) return;
        if (now && state == State.REFUSED) {
            refusals.remove(card);
            state = State.NEXT_START;
            pickedAnew = true;
        } else if (wanting.isEmpty() && pickedAnew) {
            // changed their mind, so the next start stays safe
            refusals.add(card);
            state = State.REFUSED;
            pickedAnew = false;
        }
    }

    /** Whether the device has it. */
    public boolean on() {
        return state == State.ON;
    }

    /** Whether this card isn't asked for it. */
    public boolean refuses() {
        return state == State.REFUSED;
    }
}
