# 3D quality (Phase C)

Code: `core/.../character/ModelAnalysis.kt`, `app/.../ui/screens/ModelViewer.kt`, `ModelReport.kt`.
Tests: `core/.../ModelAnalysisTest.kt`, `AppUiTest.viewerReviewTools` (real Filament rendering on the emulator),
`AppUiTest.viewerShowsTrueColours`.

## Model review (read-only)
Shown under the current model in Character Studio and in the 3D viewer. The file is never changed.
- **Geometry:** triangles and vertices.
- **Size:** height × width × depth in metres, with node transforms applied (glTF units are metres).
- **Rig.** One of:
  - none;
  - VRM humanoid (bones mapped by the file);
  - Mixamo humanoid;
  - humanoid recognised by bone names (Rigify / metarig, Unity, Unreal);
  - a skeleton that is not humanoid.

  Also shown: the joint count, and how many of the 16 core humanoid bones were found.
- **Blend shapes:** count and names.
- **Animations:** name and duration.
- **Materials:** the PBR channels (base colour factor or texture, metallic / roughness, normal map, occlusion, emissive,
  alpha mode, unlit).
- **Textures:** size and type, and whether each is colour (sRGB) or data (linear).
- **Warnings:**
  - not rigged or not humanoid;
  - no animations;
  - missing normals;
  - no materials;
  - over 1.5 M triangles;
  - textures over 4096 px;
  - over 32 materials;
  - wrong scale (under 5 cm or over 50 m);
  - a required extension the viewer cannot load;
  - unreadable texture.

## Viewer
- **Review angles:** front, ¾, side and back. Each resets the orbit camera and turns the model about its centre.
  Free orbit and zoom still work.
- **Lighting presets:**
  - Studio: the calibrated default;
  - Soft;
  - Rim: light from behind, to check the silhouette;
  - Flat: ambient light only, to judge texture colours.

  Unlit models look the same under every preset, by design.
- **Animation playback:** every animation in the file, played in a loop. Skinned meshes have their bone matrices
  updated each frame. Tapping the playing animation stops it.
- **Compare with the identity:** shows the locked identity's approved image next to the model. That is the image of
  the identity the character follows, or its own; without a lock, the approved version is used.
- **Generated reconstructions** are labelled as preview proxies. They have no skeleton and are not production models.

## Export
"Export the 3D model (GLB)" copies the stored file byte for byte to a location the user chooses, then re-reads it and
compares SHA-256 values. The character package (Phase B) also includes the model.

## Image-to-3D pictures
Each picture added for a reconstruction is checked with the engine-2 background analysis. Problems that affect the
silhouette are shown on the picture: no plain backdrop, a dark backdrop, low-contrast edges, enclosed backdrop
areas, a figure touching the edge.

## Blender guide
"Preparing a model in Blender" in the import section covers scale and orientation, Principled BSDF materials and
baked textures, humanoid armature naming and skin weights, shape keys, named actions, and the GLB export settings.
