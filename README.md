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

Chimera runs [Iris](https://irisshaders.dev/) and [OptiFine](https://optifine.net/home) shader packs on [VulkanMod Reforged](https://modrinth.com/mod/vulkanmod-reforged). VulkanMod Reforged is itself a port of xCollateral's [VulkanMod](https://github.com/xCollateral/vulkanmod). Vulkan offers tremendous performance uplifts compared to Mojang's legacy OpenGL renderer, but I never liked using it because I couldn't run shaders with it. While other mods do allow shaders to run on Vulkan backends in newer versions of Minecraft, I wanted to fill the gap for the older versions used for modding. 

Thus far, Chimera has been tested on 46 different shader packs, which you can find in the [test set](https://github.com/shayangohar/chimera-shaders/wiki/Compatibility).

<p align="center">
  <img src="docs/screenshots/rtx-remix-complementary-reimagined.jpg" alt="RTX Remix world with Complementary Reimagined running on Chimera">
  <br>
  <em>RTX Remix world with Complementary Reimagined running on Chimera</em>
</p>

## Features

- Runs Iris and OptiFine shader packs, with each pack's settings screen and profiles. Settings are saved in the same `<pack>.txt` file Iris uses, so they carry over.
- PBR resource packs: normal (`_n`) and specular (`_s`) textures for packs that use them.
- [DLSS](https://github.com/shayangohar/chimera-shaders/wiki/DLSS) Super Resolution and DLAA on NVIDIA RTX cards, with the pack's own TAA turned off for about 25 pack families.
- [DLSS Frame Generation](https://github.com/shayangohar/chimera-shaders/wiki/Frame-Generation) and Reflex Low Latency on RTX 40 series cards and newer, on Windows.
- Instanced rendering for [Create](https://modrinth.com/mod/create) through Chimera's own Flywheel backend (experimental, off by default).
- A shader cache on disk, so a pack you've loaded before loads faster after a restart.
- Fast Chunk Loading, which builds and uploads chunks the way Sodium does.
- [Euphoria Patches](https://modrinth.com/mod/euphoria-patches) support.
- If part of a pack fails to build, Chimera skips just that part, draws it the vanilla way, and gives you a report to send me.

## Status

I've finally reached a point where I'm happy with Chimera, but I still consider it to be in a **Beta**. On my machine<sup>1</sup>, I see around a 10-15% FPS uplift in my testing scene (sometimes up to 20%), but this will not hold across all scenes, all machines, all software, and all modpacks. I hope to keep improving on Chimera's functionality, compatibility, and expanding it to harness more of Vulkan's modern features. I am an undergraduate studying CS, so I might not have the most time to work on Chimera, but I see this mod as a pet project of mine and intend to see it realized. 

<sup>1</sup> _Tested on an RTX 5080, R7 9800X3D, 32 GB DDR5 RAM @ 1440p 16 chunks render distance. You may see different results on your machine or different results depending on the scene._

## Requirements

- Minecraft 1.21.1 with [NeoForge](https://neoforged.net/) 21.1 or newer
- [VulkanMod Reforged](https://modrinth.com/mod/vulkanmod-reforged) 0.3.5-ALPHA+1.21.1
- Java 21

## Installing

1. Install NeoForge and VulkanMod Reforged.
2. Put the Chimera jar in your `mods` folder.
3. Put shader packs in the `shaderpacks` folder.
4. Start the game and press O to choose a pack, or open video settings.

## Documentation

- [FAQ](https://github.com/shayangohar/chimera-shaders/wiki/FAQ)
- [Using Chimera](https://github.com/shayangohar/chimera-shaders/wiki/Using-Chimera)
- [Compatibility](https://github.com/shayangohar/chimera-shaders/wiki/Compatibility)
- [Known issues](https://github.com/shayangohar/chimera-shaders/wiki/Known-issues)
- [Reporting bugs](https://github.com/shayangohar/chimera-shaders/wiki/Reporting-bugs)
- [Building from source](https://github.com/shayangohar/chimera-shaders/wiki/Building-from-source)

## Building

Use JDK 21.

```bash
./gradlew build
```

The jar is written to `build/libs/`.

## Credits

Obviously, Chimera would not exist without [Iris](https://github.com/IrisShaders/Iris), so massive thanks to [IMS](https://github.com/IMS212) and the [Iris team](https://github.com/IrisShaders). 

Additional thanks to xCollateral and Rindw for [VulkanMod](https://github.com/xCollateral/VulkanMod) and [VulkanMod's NeoForge fork](https://modrinth.com/mod/vulkanmod-reforged), respectively.

## License

[LGPL-3.0-only](LICENSE). The English interface text is adapted from Iris; see [NOTICE](NOTICE). VulkanMod Reforged is a separate download and is not included in Chimera's jar.

Chimera is not affiliated with or endorsed by Iris, OptiFine, VulkanMod or VulkanMod Reforged. Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
