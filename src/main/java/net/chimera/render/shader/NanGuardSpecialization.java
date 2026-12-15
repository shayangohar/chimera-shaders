// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.FragmentConverter;
import net.chimera.shaderpack.IrisColorFormats;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;

import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;

/**
 * Switches a geometry fragment's NaN guard (FragmentConverter.withoutNanOutputs) per output location. It stays
 * where the attachment blends or holds floats; an unblended fixed-point attachment stores a NaN as 0 by itself.
 */
public final class NanGuardSpecialization {
    private NanGuardSpecialization() {
    }

    /** Specializes {@code info}'s fragment stage for its attachments, whose formats are {@code formats}. */
    public static void apply(VkGraphicsPipelineCreateInfo info, int[] formats, MemoryStack stack) {
        VkPipelineColorBlendStateCreateInfo blend = info.pColorBlendState();
        VkPipelineColorBlendAttachmentState.Buffer attachments = blend == null ? null : blend.pAttachments();
        int count = attachments == null ? 0 : Math.min(attachments.remaining(), formats.length);
        if (count == 0) return;
        VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(count, stack);
        ByteBuffer values = stack.calloc(Integer.BYTES * count);
        for (int location = 0; location < count; location++) {
            boolean guarded = guarded(attachments.get(location).blendEnable(), formats[location]);
            entries.get(location).constantID(FragmentConverter.NAN_GUARD_CONSTANT_ID + location)
                    .offset(Integer.BYTES * location).size(Integer.BYTES);
            values.putInt(Integer.BYTES * location, guarded ? 1 : 0);
        }
        VkSpecializationInfo specialization = VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(values);
        VkPipelineShaderStageCreateInfo.Buffer stages = info.pStages();
        for (int index = 0; index < info.stageCount(); index++) {
            VkPipelineShaderStageCreateInfo stage = stages.get(index);
            // a module without the guard ignores the entries
            if (stage.stage() == VK_SHADER_STAGE_FRAGMENT_BIT && stage.pSpecializationInfo() == null) {
                stage.pSpecializationInfo(specialization);
            }
        }
    }

    /** Whether the guard stays: the attachment blends, or stores a NaN as it is. */
    static boolean guarded(boolean blends, int format) {
        return blends || !IrisColorFormats.fixedPoint(format);
    }
}
