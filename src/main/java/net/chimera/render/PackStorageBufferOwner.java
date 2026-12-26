// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.shaderpack.BetweenStages;
import net.chimera.shaderpack.PackAdvancedResourcePlan;
import net.chimera.shaderpack.PackResourcePlan;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.memory.StagingBuffer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.stream.LongStream;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.VK_WHOLE_SIZE;
import static org.lwjgl.vulkan.VK10.vkCmdCopyBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdFillBuffer;

/** Owns one pack session's storage buffers (Iris bufferObject) and tracks which programs can bind them. */
public final class PackStorageBufferOwner implements AutoCloseable {
    private final PackAdvancedResourcePlan plan;
    private final Map<Integer, PackStorageBuffer> buffers = new TreeMap<>();
    /** What the first fill copies in, by buffer. */
    private final Map<Integer, byte[]> contents = new HashMap<>();
    private final Map<Integer, String> failures = new TreeMap<>();
    // a pack worker verifies the layout of an instanced program, so what that writes is concurrent
    private final Map<String, String> programFailures = new ConcurrentHashMap<>();
    private final Set<String> attachedPrograms = new ConcurrentSkipListSet<>();
    private final Set<String> installedPrograms = new ConcurrentSkipListSet<>();
    private final Set<String> verifiedLayouts = new ConcurrentSkipListSet<>();
    private final long plannedBytes;
    private int screenWidth;
    private int screenHeight;
    private boolean initialized;
    private boolean closed;
    private final Map<Integer, String> drawnWriters = new HashMap<>();
    private final Set<Integer> synchronizedWrites = new TreeSet<>();
    private final Set<String> reportedReaders = new TreeSet<>();

    public void beginExecutionFrame() {
        drawnWriters.clear();
        synchronizedWrites.clear();
    }

    /**
     * Notes a draw {@code program} recorded in {@code stage}, for the writer and reader debug log. Call after
     * the draw command is recorded, never on descriptor upload.
     */
    public void recordDraw(String program, int stage) {
        for (var binding : plan.storageBuffers(program)) {
            if (!binding.supported() || !buffers.containsKey(binding.logicalIndex())
                    || (binding.stageMask() & stage) == 0) continue;
            int index = binding.logicalIndex();
            if (stage == VK_SHADER_STAGE_VERTEX_BIT) {
                drawnWriters.put(index, program);
                synchronizedWrites.remove(index);
            } else if (stage == VK10.VK_SHADER_STAGE_FRAGMENT_BIT
                    && drawnWriters.containsKey(index) && synchronizedWrites.contains(index)
                    && reportedReaders.add(program + ":" + index)) {
                ChimeraMod.LOGGER.debug("[chimera] storage execution: writer={},reader={},offset=0,range={},"
                        + "writerDrawn=true,barrierRecorded=true,readerDrawn=true",
                        drawnWriters.get(index), program, binding.size());
            }
        }
    }

    public PackStorageBufferOwner(PackAdvancedResourcePlan plan) {
        this(plan, 1, 1, Set.of());
    }

    private PackStorageBufferOwner(PackAdvancedResourcePlan plan, int screenWidth, int screenHeight,
                                   Set<Integer> computeBuffers) {
        this.plan = plan == null ? PackAdvancedResourcePlan.empty() : plan;
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.plannedBytes = totalBytes(used(this.plan, computeBuffers).stream()
                .map(this.plan.buffers()::get)
                .filter(Objects::nonNull)
                .mapToLong(spec -> spec.bytes(screenWidth, screenHeight)));
    }

    /** Buffer sizes summed, saturating at Long.MAX_VALUE so an oversized relative buffer never logs negative. */
    static long totalBytes(LongStream sizes) {
        return sizes.reduce(0L, (total, bytes) -> total > Long.MAX_VALUE - bytes ? Long.MAX_VALUE : total + bytes);
    }

    /** The buffers a program or a pass compute binds. */
    private static Set<Integer> used(PackAdvancedResourcePlan plan, Set<Integer> computeBuffers) {
        Set<Integer> used = new TreeSet<>(plan.programBuffers());
        used.addAll(computeBuffers);
        return used;
    }

    /**
     * The session's buffers that a program or pass compute binds, relative ones sized for this screen, with the
     * files under {@code shadersDir} they start from. As in Iris, only the device bounds a buffer.
     */
    public static PackStorageBufferOwner load(PackAdvancedResourcePlan plan, Path shadersDir, int screenWidth,
                                              int screenHeight, Set<Integer> computeBuffers) {
        return load(plan, shadersDir, screenWidth, screenHeight, computeBuffers, PackStorageBuffer::new);
    }

    /** The same with buffers of each size from {@code allocate}. */
    static PackStorageBufferOwner load(PackAdvancedResourcePlan plan, Path shadersDir, int screenWidth,
                                       int screenHeight, Set<Integer> computeBuffers,
                                       IntFunction<PackStorageBuffer> allocate) {
        PackStorageBufferOwner owner = new PackStorageBufferOwner(plan, screenWidth, screenHeight, computeBuffers);
        long maxRange = maxRange();
        for (Integer index : used(owner.plan, computeBuffers)) {
            PackAdvancedResourcePlan.BufferSpec spec = owner.plan.buffers().get(index);
            if (spec == null || !spec.supported()) continue;
            long bytes = spec.bytes(screenWidth, screenHeight);
            // maxRange also caps the size at an int, which the host sizes buffers with
            if (bytes > maxRange) {
                owner.failures.put(index, "STORAGE_BUFFER_DEVICE_RANGE_UNSUPPORTED:" + index);
                continue;
            }
            try {
                byte[] content = content(shadersDir, spec);
                owner.buffers.put(index, allocate.apply((int) bytes));
                if (content.length > 0) owner.contents.put(index, content);
            } catch (IOException failure) {
                ChimeraMod.LOGGER.warn("[chimera] storage buffer {}: {}", index, failure.toString());
                owner.failures.put(index, "STORAGE_BUFFER_CONTENT_FAILED:" + index);
            } catch (RuntimeException failure) {
                owner.failures.put(index, "STORAGE_BUFFER_ALLOCATION_FAILED:" + index);
            }
        }
        return owner;
    }

    /**
     * The bytes a buffer starts with. None for a file the pack lacks, whose buffer Iris leaves out and GL then
     * reads as zero; a file larger than its buffer fails, as it fails Iris's load.
     */
    static byte[] content(Path shadersDir, PackAdvancedResourcePlan.BufferSpec spec) throws IOException {
        if (spec.contentFile().isEmpty()) return new byte[0];
        Path file = PackResourcePlan.resolvePath(shadersDir, spec.contentFile());
        if (file == null) {
            ChimeraMod.LOGGER.warn("[chimera] storage buffer {} starts empty, as the pack has no {}",
                    spec.logicalIndex(), spec.contentFile());
            return new byte[0];
        }
        if (Files.size(file) > spec.size()) {
            throw new IOException(spec.contentFile() + " is larger than its buffer of " + spec.size() + " bytes");
        }
        return Files.readAllBytes(file);
    }

    /** The largest buffer the device binds and the host can size, which sizes buffers with an int. */
    private static long maxRange() {
        long device = DeviceManager.deviceProperties == null ? Long.MAX_VALUE
                : unsignedStorageBufferRange(DeviceManager.deviceProperties.limits().maxStorageBufferRange());
        return Math.min(device, Integer.MAX_VALUE);
    }

    /** Vulkan exposes this limit as an unsigned 32-bit value. */
    public static long unsignedStorageBufferRange(int rawValue) {
        return Integer.toUnsignedLong(rawValue);
    }

    /**
     * Recreates and zero-fills each relative buffer for the main target's new size, as Iris's
     * ShaderStorageBufferHolder.hasResizedScreen does. Returns the buffers that could not grow, for the caller
     * to turn the pack off, or null.
     */
    public String fitRelativeBuffers(VkCommandBuffer commandBuffer, int width, int height) {
        if (commandBuffer == null || closed || (width == screenWidth && height == screenHeight)) return null;
        screenWidth = width;
        screenHeight = height;
        boolean filled = false;
        List<String> unfit = new ArrayList<>();
        for (Map.Entry<Integer, PackStorageBuffer> entry : buffers.entrySet()) {
            PackAdvancedResourcePlan.BufferSpec spec = plan.buffers().get(entry.getKey());
            if (spec == null || !spec.relative()) continue;
            String size = width + "x" + height;
            long bytes = spec.bytes(width, height);
            if (!refit(entry.getKey(), bytes, maxRange(), size, entry.getValue()::recreate)) {
                unfit.add("storage buffer " + entry.getKey() + " (" + bytes + " bytes at " + size + ")");
                continue;
            }
            // before the session's first fill (initialize), that fill covers the new buffer
            if (initialized) {
                vkCmdFillBuffer(commandBuffer, entry.getValue().getId(), 0L, VK_WHOLE_SIZE, 0);
                filled = true;
            }
        }
        if (filled) PackVulkanBarriers.afterStorageBufferTransfer(commandBuffer);
        return unfit.isEmpty() ? null : String.join(", ", unfit) + " could not grow";
    }

    /**
     * Recreates one relative buffer, or keeps the old one when the device cannot take the size; reading past
     * its end is undefined without robustBufferAccess, so the caller then turns the pack off.
     */
    static boolean refit(int index, long bytes, long maxRange, String size, IntConsumer recreate) {
        if (bytes > maxRange) {
            ChimeraMod.LOGGER.warn("[chimera] storage buffer {} needs {} bytes at {}, past the device range",
                    index, bytes, size);
            return false;
        }
        try {
            recreate.accept((int) bytes);
            return true;
        } catch (RuntimeException failure) {
            ChimeraMod.LOGGER.warn("[chimera] storage buffer {} could not be recreated at {} ({} bytes): {}",
                    index, size, bytes, failure.toString());
            return false;
        }
    }

    public PackStorageBuffer buffer(int logicalIndex) {
        return buffers.get(logicalIndex);
    }

    /** The buffer a program's block binds, found by block or instance name; null when there is none. */
    public PackStorageBuffer buffer(String program, String blockName, String instanceName) {
        if (program == null) return null;
        for (PackAdvancedResourcePlan.StorageBufferBinding binding
                : plan.storageBuffers(program)) {
            boolean blockMatches = blockName != null && blockName.equals(binding.blockName());
            boolean instanceMatches = instanceName != null && !instanceName.isBlank()
                    && instanceName.equals(binding.instanceName());
            if (blockMatches || instanceMatches) {
                return buffers.get(binding.logicalIndex());
            }
        }
        return null;
    }

    /** Why {@code bufferObject.<index>} was not allocated, or null. */
    public String failure(int index) {
        return failures.get(index);
    }

    public boolean programAvailable(String program) {
        if (program == null || plan.storageBuffers(program).isEmpty()) return true;
        var bindings = plan.storageBuffers(program);
        if (bindings.stream()
                .anyMatch(value -> !value.supported() || !buffers.containsKey(value.logicalIndex()))) {
            bindings.stream()
                    .filter(value -> value.supported() && !buffers.containsKey(value.logicalIndex()))
                    .findFirst()
                    .ifPresent(value -> programFailures.put(program,
                            "STORAGE_BUFFER_UNAVAILABLE:" + value.logicalIndex()));
            return false;
        }
        String failure = bindings.stream()
                .map(value -> failures.get(value.logicalIndex()))
                .filter(value -> value != null)
                .findFirst().orElse(null);
        if (failure != null) {
            programFailures.put(program, failure);
            return false;
        }
        if (DeviceManager.deviceProperties != null) {
            var limits = DeviceManager.deviceProperties.limits();
            String limit = limitFailure(program, bindings, limits.maxDescriptorSetStorageBuffersDynamic(),
                    limits.maxPerStageDescriptorStorageBuffers());
            if (limit != null) {
                programFailures.put(program, limit);
                return false;
            }
        }
        return true;
    }

    /**
     * Why the device's descriptor limits refuse {@code program}'s storage buffers, or null. The limits are
     * unsigned: AMD reports 0xFFFFFFFF, which a signed compare would read as -1.
     */
    static String limitFailure(String program, List<PackAdvancedResourcePlan.StorageBufferBinding> bindings,
                               int setDynamicLimit, int perStageLimit) {
        long all = bindings.stream().map(PackAdvancedResourcePlan.StorageBufferBinding::logicalIndex)
                .distinct().count();
        if (all > Integer.toUnsignedLong(setDynamicLimit)) {
            return "STORAGE_BUFFER_DESCRIPTOR_LIMIT:" + program;
        }
        long stageLimit = Integer.toUnsignedLong(perStageLimit);
        if (descriptors(bindings, VK_SHADER_STAGE_FRAGMENT_BIT) > stageLimit
                || descriptors(bindings, VK_SHADER_STAGE_VERTEX_BIT) > stageLimit) {
            return "STORAGE_BUFFER_STAGE_LIMIT:" + program;
        }
        return null;
    }

    /** The distinct buffers {@code bindings} give the stages in {@code stages}. */
    private static long descriptors(List<PackAdvancedResourcePlan.StorageBufferBinding> bindings, int stages) {
        return bindings.stream().filter(value -> (value.stageMask() & stages) != 0)
                .map(PackAdvancedResourcePlan.StorageBufferBinding::logicalIndex).distinct().count();
    }

    public Map<Integer, String> failures() {
        return Map.copyOf(failures);
    }

    public long allocatedBytes() {
        return buffers.values().stream().mapToLong(PackStorageBuffer::getBufferSize).sum();
    }

    public long plannedBytes() {
        return plannedBytes;
    }

    public long initializedBytes() {
        return initialized ? allocatedBytes() : 0L;
    }

    public long failedBytes() {
        return totalBytes(failures.keySet().stream()
                .map(plan.buffers()::get)
                .filter(Objects::nonNull)
                .mapToLong(spec -> spec.bytes(screenWidth, screenHeight)));
    }

    public String failureReason(String program) {
        if (program == null || plan.storageBuffers(program).isEmpty()) {
            return "STORAGE_BUFFER_OWNER_UNAVAILABLE";
        }
        String programFailure = programFailures.get(program);
        if (programFailure != null) return programFailure;
        for (PackAdvancedResourcePlan.StorageBufferBinding binding : plan.storageBuffers(program)) {
            if (!binding.supported()) {
                return binding.deviations().stream().findFirst()
                        .orElse("STORAGE_BUFFER_PROGRAM_UNSUPPORTED:" + program);
            }
            String failure = failures.get(binding.logicalIndex());
            if (failure != null) return failure;
        }
        return "STORAGE_BUFFER_DESCRIPTOR_LIMIT:" + program;
    }

    /** Fills every buffer with its content, or zeros past it, once per session. */
    public boolean initialize(VkCommandBuffer commandBuffer) {
        return initialize(commandBuffer, Vulkan::getStagingBuffer);
    }

    /** The same, with the contents staged in the buffer {@code staging} gives. */
    boolean initialize(VkCommandBuffer commandBuffer, Supplier<StagingBuffer> staging) {
        if (commandBuffer == null || closed || initialized || buffers.isEmpty()) return false;
        for (Map.Entry<Integer, PackStorageBuffer> entry : buffers.entrySet()) {
            if (!plan.buffers().containsKey(entry.getKey())) return false;
            byte[] content = contents.remove(entry.getKey());
            long filled = 0L;
            if (content != null) {
                filled = upload(commandBuffer, staging.get(), entry.getValue(), content);
                ChimeraMod.LOGGER.debug("[chimera] storage buffer {} starts with the {} bytes of {}", entry.getKey(),
                        content.length, plan.buffers().get(entry.getKey()).contentFile());
            }
            if (filled < entry.getValue().getBufferSize()) {
                vkCmdFillBuffer(commandBuffer, entry.getValue().getId(), filled, VK_WHOLE_SIZE, 0);
            }
        }
        PackVulkanBarriers.afterStorageBufferTransfer(commandBuffer);
        initialized = true;
        return true;
    }

    /** Copies {@code content} in, padded with zeros to the multiple of 4 a fill starts at; returns where it ends. */
    private static long upload(VkCommandBuffer commandBuffer, StagingBuffer staging, PackStorageBuffer buffer,
                               byte[] content) {
        int size = Math.min((content.length + 3) & ~3, buffer.getBufferSize());
        ByteBuffer bytes = MemoryUtil.memCalloc(size);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            bytes.put(content).rewind();
            staging.copyBuffer(size, bytes);
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack).srcOffset(staging.getOffset()).size(size);
            vkCmdCopyBuffer(commandBuffer, staging.getId(), buffer.getId(), region);
        } finally {
            MemoryUtil.memFree(bytes);
        }
        return size;
    }

    /** Checks the shaders against the planned descriptor layout before the pipeline is made; the mismatch, or null. */
    public String verifyLayout(String program, String vertex, String fragment,
            List<PackAdvancedResourcePlan.DescriptorBinding> descriptors) {
        return verifyLayout(program, vertex, BetweenStages.NONE, fragment, descriptors);
    }

    /** The same over every stage the program runs, the stages {@code between} its vertex and fragment too. */
    public String verifyLayout(String program, String vertex, BetweenStages between, String fragment,
            List<PackAdvancedResourcePlan.DescriptorBinding> descriptors) {
        String mismatch = PackAdvancedResourcePlan.layoutMismatch(
                plan.bindingLayout(program), vertex, between, fragment, descriptors);
        if (mismatch == null) {
            verifiedLayouts.add(program);
            programFailures.remove(program);
        } else {
            verifiedLayouts.remove(program);
            attachedPrograms.remove(program);
            installedPrograms.remove(program);
            programFailures.put(program, mismatch);
        }
        return mismatch;
    }

    public boolean layoutVerified(String program) {
        return verifiedLayouts.contains(program);
    }
    /** Makes earlier storage buffer writes visible to the work recorded next. */
    public void prepareForUse(VkCommandBuffer commandBuffer) {
        if (commandBuffer == null || closed || !initialized || buffers.isEmpty()) return;
        PackVulkanBarriers.beforeStorageBufferUse(commandBuffer, buffers.values());
        synchronizedWrites.addAll(drawnWriters.keySet());
    }

    /** Connects the planned descriptors to their session-owned buffers. */
    public boolean attachPipeline(GraphicsPipeline pipeline, String program) {
        if (pipeline == null || !programAvailable(program)) return false;
        if (!layoutVerified(program)) {
            programFailures.putIfAbsent(program, "DESCRIPTOR_LAYOUT_UNVERIFIED:" + program);
            return false;
        }
        for (PackAdvancedResourcePlan.StorageBufferBinding binding : plan.storageBuffers(program)) {
            PackStorageBuffer storage = buffers.get(binding.logicalIndex());
            if (storage == null) return false;
            PackStorageBufferDescriptor descriptor = pipeline.getBuffers().stream()
                    .filter(buffer -> buffer.getBinding() == binding.rewrittenBinding())
                    .filter(PackStorageBufferDescriptor.class::isInstance)
                    .map(PackStorageBufferDescriptor.class::cast)
                    .findFirst().orElse(null);
            if (descriptor == null) return false;
            descriptor.setUniformBuffer(storage);
        }
        attachedPrograms.add(program);
        return true;
    }

    /** Records that the runtime installed the pipeline after descriptor attachment. */
    public void markPipelineInstalled(String program) {
        if (program != null && descriptorAttached(program) && layoutVerified(program)) {
            installedPrograms.add(program);
        }
    }

    public boolean descriptorAttached(String program) {
        return plan.storageBuffers(program).isEmpty() || attachedPrograms.contains(program);
    }

    public boolean pipelineInstalled(String program) {
        return plan.storageBuffers(program).isEmpty() || installedPrograms.contains(program);
    }

    /** The status of the storage path from {@code writer} to {@code reader}, for the debug log. */
    public String storagePathStatus(String writer, String reader) {
        Set<Integer> writerBuffers = logicalBuffers(writer);
        Set<Integer> readerBuffers = logicalBuffers(reader);
        Set<Integer> shared = new TreeSet<>(writerBuffers);
        shared.retainAll(readerBuffers);
        boolean planned = !shared.isEmpty();
        boolean allocated = planned && shared.stream().allMatch(buffers::containsKey);
        boolean ready = allocated && initialized
                && descriptorAttached(writer) && descriptorAttached(reader)
                && pipelineInstalled(writer) && pipelineInstalled(reader)
                && layoutVerified(writer) && layoutVerified(reader);
        String missing = ready ? "none" : missingLink(writer, reader, planned, allocated);
        return "writer=" + writer + ",reader=" + reader
                + ",planned=" + planned
                + ",allocated=" + allocated
                + ",initialized=" + initialized
                + ",writerDescriptor=" + descriptorAttached(writer)
                + ",readerDescriptor=" + descriptorAttached(reader)
                + ",writerPipeline=" + pipelineInstalled(writer)
                + ",readerPipeline=" + pipelineInstalled(reader)
                + ",writerLayout=" + layoutVerified(writer) + ",readerLayout=" + layoutVerified(reader)
                + ",ready=" + ready + ",missing=" + missing;
    }

    /** The first unready link of a storage path, a program's recorded failure first. */
    private String missingLink(String writer, String reader, boolean planned, boolean allocated) {
        if (programFailures.containsKey(writer)) return programFailures.get(writer);
        if (programFailures.containsKey(reader)) return programFailures.get(reader);
        if (!layoutVerified(writer)) return "DESCRIPTOR_LAYOUT_UNVERIFIED:" + writer;
        if (!layoutVerified(reader)) return "DESCRIPTOR_LAYOUT_UNVERIFIED:" + reader;
        if (!planned) return "MISSING_DECLARATION";
        if (!allocated) return "MISSING_ALLOCATION";
        if (!initialized) return "MISSING_INITIALIZATION";
        if (!descriptorAttached(writer)) return "MISSING_WRITER_DESCRIPTOR";
        if (!descriptorAttached(reader)) return "MISSING_READER:" + reader;
        if (!pipelineInstalled(writer)) return "MISSING_WRITER_PIPELINE";
        return "MISSING_READER:" + reader;
    }

    private Set<Integer> logicalBuffers(String program) {
        Set<Integer> result = new TreeSet<>();
        for (PackAdvancedResourcePlan.StorageBufferBinding binding : plan.storageBuffers(program)) {
            if (binding.supported() && binding.logicalIndex() >= 0) {
                result.add(binding.logicalIndex());
            }
        }
        return result;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        buffers.values().forEach(PackStorageBuffer::freeBuffer);
        buffers.clear();
        contents.clear();
        failures.clear();
        programFailures.clear();
        attachedPrograms.clear();
        installedPrograms.clear();
        verifiedLayouts.clear();
        initialized = false;
    }
}
