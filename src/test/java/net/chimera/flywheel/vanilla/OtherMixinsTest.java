// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A renderer another mod injects into is told from one that only Chimera does. */
final class OtherMixinsTest {
    private static class Renderer {
        final Runnable lambda = () -> render();

        void render() {
        }
    }

    private static final class Hooked extends Renderer {
        void wrapWithCondition$bfk000$chimera$leaveBoardToInstance() {
        }
    }

    private static class Swinging extends Renderer {
        void handler$zzb000$amendments$renderEnhancedSign() {
        }
    }

    private static final class Inherits extends Swinging {
    }

    @Test
    void anInjectedMethodGivesAMixinAway() {
        assertFalse(OtherMixins.injectInto(Renderer.class, Object.class), "a lambda is the class's own");
        assertFalse(OtherMixins.injectInto(Hooked.class, Object.class), "Chimera's own");
        assertTrue(OtherMixins.injectInto(Swinging.class, Object.class));
        assertTrue(OtherMixins.injectInto(Inherits.class, Object.class), "in the class it extends");
        assertFalse(OtherMixins.injectInto(Inherits.class, Swinging.class), "below the class that is searched");
    }
}
