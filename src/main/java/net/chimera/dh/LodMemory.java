// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.util.List;
import net.chimera.ChimeraMod;
import net.chimera.render.GrownBuffer;
import net.chimera.render.HandleRetirement;
import net.chimera.render.Uploads;
import net.vulkanmod.vulkan.Synchronization;
import net.vulkanmod.vulkan.memory.UniformBuffer;

/** Pages in VulkanMod's memory: in the GPU's while it has room to spare, then in the computer's. */
final class LodMemory implements LodPages.Memory {
    /** A page VulkanMod can point a descriptor at. */
    static final class BufferPage extends LodPages.Page {
        final UniformBuffer buffer;
        private final long address;

        private BufferPage(int bytes, LodPages.Kind kind, boolean deviceMemory) {
            super(bytes, kind);
            buffer = GrownBuffer.fixed(bytes, deviceMemory);
            address = !deviceMemory || GrownBuffer.direct() ? buffer.getPointer() : 0;
        }

        @Override
        long address() {
            return address;
        }

        @Override
        void destroy() {
            buffer.freeBuffer();
        }
    }

    private final Uploads uploads = new Uploads();
    private UniformBuffer staging;
    private boolean outside;

    @Override
    public LodPages.Page page(int bytes, LodPages.Kind kind) {
        LodPages.Page page = page(bytes, kind, true);
        if (page != null) return page;
        page = page(bytes, kind, false);
        if (page != null && !outside) {
            outside = true;
            ChimeraMod.LOGGER.info("[chimera] distant horizons: graphics memory is nearly full, so more LODs go to"
                    + " main memory");
        }
        return page;
    }

    private static LodPages.Page page(int bytes, LodPages.Kind kind, boolean deviceMemory) {
        if (!MemoryBudget.fits(bytes, deviceMemory)) return null;
        try {
            return new BufferPage(bytes, kind, deviceMemory);
        } catch (RuntimeException failure) {
            ChimeraMod.LOGGER.debug("[chimera] distant horizons: no page of {} bytes", bytes, failure);
            return null;
        }
    }

    @Override
    public long staging() {
        if (staging == null) staging = GrownBuffer.fixed(LodPages.STAGING_BYTES, false);
        return staging.getPointer();
    }

    @Override
    public void copy(List<LodPages.Copy> copies) {
        for (LodPages.Copy copy : copies) {
            uploads.copy(staging.getId(), copy.from(), ((BufferPage) copy.range().page).buffer.getId(), copy.target(),
                    copy.bytes());
        }
        uploads.submit();
    }

    @Override
    public void awaitCopies() {
        Synchronization.INSTANCE.waitFences();
    }

    @Override
    public void afterFrames(Runnable done) {
        HandleRetirement.retire(done);
    }
}
