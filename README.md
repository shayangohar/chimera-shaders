<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/logo/chimera-logo-dark.svg">
    <img src="docs/logo/chimera-logo-light.svg" alt="Chimera" width="440">
  </picture>
</h1>

<p align="center">
  <a href="https://github.com/shayangohar/chimera-shaders/actions/workflows/build.yml"><img src="https://github.com/shayangohar/chimera-shaders/actions/workflows/build.yml/badge.svg" alt="Build status"></a>
  <a href="https://www.curseforge.com/minecraft/mc-mods/chimera-shaders"><img src="https://img.shields.io/badge/CurseForge-download-F16436?style=flat-square&logo=curseforge&logoColor=white" alt="Download Chimera on CurseForge"></a>
</p>

Chimera runs [Iris](https://irisshaders.dev/) and [OptiFine](https://optifine.net/home) shader packs on [VulkanMod Reforged](https://modrinth.com/mod/vulkanmod-reforged) for **Minecraft 1.21.1 on NeoForge**. You can use your existing shader packs and keep your Iris settings. Depending on your hardware, you may see as high as 80% more FPS. Chimera also comes with a suite of optimizations and mod compatibility with Create, Create: Aeronautics / Sable, and Distant Horizons. 

<p align="center">
  <img src="docs/screenshots/rtx-remix-complementary-reimagined.jpg" alt="RTX Remix world with Complementary Reimagined running on Chimera">
  <br>
  <em>RTX Remix world with Complementary Reimagined running on Chimera</em>
</p>

## Installation

1. Set up Minecraft 1.21.1 with [NeoForge](https://neoforged.net/) 21.1.66 or newer and Java 21.
2. Put [Chimera](https://www.curseforge.com/minecraft/mc-mods/chimera-shaders) and [VulkanMod Reforged 0.3.5-ALPHA+1.21.1](https://modrinth.com/mod/vulkanmod-reforged/version/qsEMQHT9) in the game's `mods` folder. Remove Iris and OptiFine if installed.
3. Put your shader pack ZIP files in `shaderpacks`. Start the game, press **O**, select a pack and click **Apply**.

## Features

- [NVIDIA DLSS](https://github.com/shayangohar/chimera-shaders/wiki/DLSS) and [AMD FSR](https://github.com/shayangohar/chimera-shaders/wiki/FSR) upscaling
- [DLSS and FSR Frame Generation](https://github.com/shayangohar/chimera-shaders/wiki/Frame-Generation), plus NVIDIA Reflex
- Built-in Flywheel support for [Create](https://modrinth.com/mod/create), including [Colorwheel](https://modrinth.com/mod/colorwheel) shader programs
- [Create Aeronautics](https://modrinth.com/mod/create-aeronautics) and [Distant Horizons](https://modrinth.com/mod/distanthorizons) support
- [Faster rendering](https://github.com/shayangohar/chimera-shaders/wiki/Using-Chimera#instancing-and-create) of chests, signs, item frames, dropped items and more
- A suite of [optimizations](https://github.com/shayangohar/chimera-shaders/wiki/Using-Chimera#terrain-and-chunk-loading)
- Shader cache for faster pack loading

## Status

View the [wiki](https://github.com/shayangohar/chimera-shaders/wiki) for more in-depth documentation.

Chimera is in beta. The [compatibility list](https://github.com/shayangohar/chimera-shaders/wiki/Compatibility) covers 50 tested packs and includes notes on Create Aeronautics, Euphoria Patches and other mods. Performance varies by scene, shader pack and hardware.

See the [settings guide](https://github.com/shayangohar/chimera-shaders/wiki/Using-Chimera) and [FAQ](https://github.com/shayangohar/chimera-shaders/wiki/FAQ) for setup help. If something looks wrong, check the [known issues](https://github.com/shayangohar/chimera-shaders/wiki/Known-issues) or [report a bug](https://github.com/shayangohar/chimera-shaders/issues).

## Building

Run `./gradlew build` with JDK 21. The JAR goes in `build/libs/`. See [Building from source](https://github.com/shayangohar/chimera-shaders/wiki/Building-from-source) for Windows instructions and shader pack tests.

## Credits

- [IMS](https://github.com/IMS212) and the [Iris team](https://github.com/IrisShaders) for [Iris](https://github.com/IrisShaders/Iris), the reference for shader pack behavior and the basis for Chimera's English interface text.
- xCollateral for [VulkanMod](https://github.com/xCollateral/VulkanMod) and Rindw for its NeoForge port, [VulkanMod Reforged](https://modrinth.com/mod/vulkanmod-reforged).
- Jozufozu and PepperCode1 for [Flywheel](https://github.com/Engine-Room/Flywheel) and [Vanillin](https://modrinth.com/mod/flw-vanillin), which Chimera's instanced rendering builds on.

## License

[LGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) for third-party credits and licenses. Chimera includes Flywheel. VulkanMod Reforged is a separate download.

Chimera is not affiliated with or endorsed by Iris, OptiFine, VulkanMod or VulkanMod Reforged. Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
