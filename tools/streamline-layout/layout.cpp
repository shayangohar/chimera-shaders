// SPDX-License-Identifier: LGPL-3.0-only
//
// Prints the sizes, versions, GUIDs and the field offsets Chimera uses of the Streamline structs it fills, as MSVC
// lays them out.
// Rerun it for a new Streamline SDK, from a Visual Studio x64 prompt:
//
//   cl /nologo /std:c++17 /EHsc /I <sdk>\include /I <VulkanSDK>\Include layout.cpp
//   layout.exe > ..\..\src\main\resources\assets\chimera\streamline\layout.txt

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
    FIELD(BaseStructure, structType) FIELD(BaseStructure, structVersion)
    STRUCT(Preferences)
    FIELD(Preferences, logLevel) FIELD(Preferences, pathsToPlugins) FIELD(Preferences, numPathsToPlugins)
    FIELD(Preferences, pathToLogsAndData) FIELD(Preferences, logMessageCallback) FIELD(Preferences, flags)
    FIELD(Preferences, featuresToLoad) FIELD(Preferences, numFeaturesToLoad) FIELD(Preferences, engineVersion)
    FIELD(Preferences, projectId) FIELD(Preferences, renderAPI)
    STRUCT(FeatureRequirements)
    FIELD(FeatureRequirements, driverVersionRequired)
    STRUCT(AdapterInfo)
    FIELD(AdapterInfo, deviceLUID) FIELD(AdapterInfo, deviceLUIDSizeInBytes) FIELD(AdapterInfo, vkPhysicalDevice)
    STRUCT(Resource)
    FIELD(Resource, native) FIELD(Resource, view) FIELD(Resource, state) FIELD(Resource, width)
    FIELD(Resource, height) FIELD(Resource, nativeFormat) FIELD(Resource, mipLevels) FIELD(Resource, arrayLayers)
    FIELD(Resource, usage)
    STRUCT(ResourceTag, nullptr, 0, sl::ResourceLifecycle::eOnlyValidNow)
    FIELD(ResourceTag, resource) FIELD(ResourceTag, type) FIELD(ResourceTag, lifecycle) FIELD(ResourceTag, extent)
    STRUCT(ViewportHandle, 0u)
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
    FIELD(DLSSGOptions, bReserved15)
    STRUCT(DLSSGState)
    FIELD(DLSSGState, status) FIELD(DLSSGState, numFramesActuallyPresented)
    FIELD(DLSSGState, numFramesToGenerateMax)
    STRUCT(ReflexOptions)
    FIELD(ReflexOptions, mode)
    return 0;
}
