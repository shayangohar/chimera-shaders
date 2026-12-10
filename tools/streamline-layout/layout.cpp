// SPDX-License-Identifier: LGPL-3.0-only
//
// Prints the sizes, versions, GUIDs and field offsets of the Streamline structs Chimera fills, as MSVC lays them
// out. Chimera reads the output from src/main/resources/assets/chimera/streamline/layout.txt, so no offset is
// copied by hand. Rerun it for a new Streamline SDK, from a Visual Studio x64 prompt:
//
//   cl /nologo /std:c++17 /EHsc /I <sdk>\include /I <VulkanSDK>\Include layout.cpp
//   layout.exe > ..\..\src\main\resources\assets\chimera\streamline\layout.txt

// ViewportHandle keeps its value private, and MSVC's library refuses a redefined keyword without this
#define _ALLOW_KEYWORD_MACROS
#define private public
#define protected public
#include <cstddef>
#include <cstdio>
#include <vulkan/vulkan.h>
#include "sl.h"
#include "sl_dlss_g.h"
#include "sl_helpers_vk.h"
#include "sl_pcl.h"
#include "sl_reflex.h"

static void header(const char* name, size_t size, const sl::BaseStructure& made) {
    const sl::StructType& g = made.structType;
    printf("%s size %zu\n%s version %zu\n", name, size, name, made.structVersion);
    printf("%s guid %08x%04x%04x", name, g.data1, g.data2, g.data3);
    for (unsigned char byte : g.data4) printf("%02x", byte);
    printf("\n");
}

#define STRUCT(T, ...) header(#T, sizeof(sl::T), sl::T(__VA_ARGS__));
#define FIELD(T, f) printf("%s.%s %zu\n", #T, #f, offsetof(sl::T, f));

int main() {
    printf("sdk version %llx\n", (unsigned long long) sl::kSDKVersion);
    printf("BaseStructure size %zu\n", sizeof(sl::BaseStructure));
    FIELD(BaseStructure, next) FIELD(BaseStructure, structType) FIELD(BaseStructure, structVersion)
    STRUCT(Preferences)
    FIELD(Preferences, showConsole) FIELD(Preferences, logLevel) FIELD(Preferences, pathsToPlugins)
    FIELD(Preferences, numPathsToPlugins) FIELD(Preferences, pathToLogsAndData)
    FIELD(Preferences, logMessageCallback) FIELD(Preferences, flags) FIELD(Preferences, featuresToLoad)
    FIELD(Preferences, numFeaturesToLoad) FIELD(Preferences, applicationId) FIELD(Preferences, engine)
    FIELD(Preferences, engineVersion) FIELD(Preferences, projectId) FIELD(Preferences, renderAPI)
    STRUCT(FeatureRequirements)
    FIELD(FeatureRequirements, flags) FIELD(FeatureRequirements, osVersionDetected)
    FIELD(FeatureRequirements, osVersionRequired) FIELD(FeatureRequirements, driverVersionDetected)
    FIELD(FeatureRequirements, driverVersionRequired) FIELD(FeatureRequirements, vkNumComputeQueuesRequired)
    FIELD(FeatureRequirements, vkNumGraphicsQueuesRequired) FIELD(FeatureRequirements, vkNumDeviceExtensions)
    FIELD(FeatureRequirements, vkDeviceExtensions) FIELD(FeatureRequirements, vkNumInstanceExtensions)
    FIELD(FeatureRequirements, vkInstanceExtensions) FIELD(FeatureRequirements, vkNumFeatures12)
    FIELD(FeatureRequirements, vkFeatures12) FIELD(FeatureRequirements, vkNumFeatures13)
    FIELD(FeatureRequirements, vkFeatures13) FIELD(FeatureRequirements, vkNumOpticalFlowQueuesRequired)
    STRUCT(AdapterInfo)
    FIELD(AdapterInfo, deviceLUID) FIELD(AdapterInfo, deviceLUIDSizeInBytes) FIELD(AdapterInfo, vkPhysicalDevice)
    STRUCT(Resource)
    FIELD(Resource, type) FIELD(Resource, native) FIELD(Resource, memory) FIELD(Resource, view)
    FIELD(Resource, state) FIELD(Resource, width) FIELD(Resource, height) FIELD(Resource, nativeFormat)
    FIELD(Resource, mipLevels) FIELD(Resource, arrayLayers) FIELD(Resource, flags) FIELD(Resource, usage)
    STRUCT(ResourceTag, nullptr, 0, sl::ResourceLifecycle::eOnlyValidNow)
    FIELD(ResourceTag, resource) FIELD(ResourceTag, type) FIELD(ResourceTag, lifecycle) FIELD(ResourceTag, extent)
    STRUCT(ViewportHandle, 0u)
    FIELD(ViewportHandle, value)
    STRUCT(Constants)
    FIELD(Constants, cameraViewToClip) FIELD(Constants, clipToCameraView) FIELD(Constants, clipToLensClip)
    FIELD(Constants, clipToPrevClip) FIELD(Constants, prevClipToClip) FIELD(Constants, jitterOffset)
    FIELD(Constants, mvecScale) FIELD(Constants, cameraPinholeOffset) FIELD(Constants, cameraPos)
    FIELD(Constants, cameraUp) FIELD(Constants, cameraRight) FIELD(Constants, cameraFwd)
    FIELD(Constants, cameraNear) FIELD(Constants, cameraFar) FIELD(Constants, cameraFOV)
    FIELD(Constants, cameraAspectRatio) FIELD(Constants, motionVectorsInvalidValue)
    FIELD(Constants, depthInverted) FIELD(Constants, cameraMotionIncluded) FIELD(Constants, motionVectors3D)
    FIELD(Constants, reset) FIELD(Constants, orthographicProjection) FIELD(Constants, motionVectorsDilated)
    FIELD(Constants, motionVectorsJittered) FIELD(Constants, minRelativeLinearDepthObjectSeparation)
    STRUCT(DLSSGOptions)
    FIELD(DLSSGOptions, mode) FIELD(DLSSGOptions, numFramesToGenerate) FIELD(DLSSGOptions, flags)
    FIELD(DLSSGOptions, numBackBuffers) FIELD(DLSSGOptions, mvecDepthWidth) FIELD(DLSSGOptions, mvecDepthHeight)
    FIELD(DLSSGOptions, colorWidth) FIELD(DLSSGOptions, colorHeight) FIELD(DLSSGOptions, colorBufferFormat)
    FIELD(DLSSGOptions, mvecBufferFormat) FIELD(DLSSGOptions, depthBufferFormat)
    FIELD(DLSSGOptions, hudLessBufferFormat) FIELD(DLSSGOptions, uiBufferFormat)
    FIELD(DLSSGOptions, onErrorCallback) FIELD(DLSSGOptions, bReserved15)
    FIELD(DLSSGOptions, queueParallelismMode)
    FIELD(DLSSGOptions, enableUserInterfaceRecomposition) FIELD(DLSSGOptions, dynamicTargetFrameRate)
    STRUCT(DLSSGState)
    FIELD(DLSSGState, estimatedVRAMUsageInBytes) FIELD(DLSSGState, status) FIELD(DLSSGState, minWidthOrHeight)
    FIELD(DLSSGState, numFramesActuallyPresented) FIELD(DLSSGState, numFramesToGenerateMax)
    FIELD(DLSSGState, bIsVsyncSupportAvailable) FIELD(DLSSGState, inputsProcessingCompletionFence)
    FIELD(DLSSGState, lastPresentInputsProcessingCompletionFenceValue) FIELD(DLSSGState, bIsDynamicMFGSupported)
    STRUCT(ReflexOptions)
    FIELD(ReflexOptions, mode) FIELD(ReflexOptions, frameLimitUs) FIELD(ReflexOptions, useMarkersToOptimize)
    FIELD(ReflexOptions, virtualKey) FIELD(ReflexOptions, idThread)
    STRUCT(ReflexReport)
    FIELD(ReflexReport, frameID) FIELD(ReflexReport, simStartTime) FIELD(ReflexReport, gpuRenderEndTime)
    STRUCT(ReflexReport2)
    STRUCT(ReflexState)
    FIELD(ReflexState, lowLatencyAvailable) FIELD(ReflexState, latencyReportAvailable)
    FIELD(ReflexState, frameReport) FIELD(ReflexState, frameReport2)
    printf("ReflexState.frameReportCount %d\n", sl::kReflexFrameReportCount);
    return 0;
}
