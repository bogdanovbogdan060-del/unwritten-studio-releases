# Character Studio

## What it does (honestly)
Characters are created from **your own reference images** and prepared **locally** on the phone:

| Draft style | What happens |
|---|---|
| Original | The reference as uploaded (orientation-corrected), cropped around the character |
| Cut-out | Background removed by flood fill from the image border; colours inside the character are never touched (best with a plain backdrop) |
| Sticker | Cut-out plus an outline around the silhouette (2D mascot style) |

There is **no AI image generation**: the app cannot invent new poses, angles or a redrawn version of your
character. That needs an image-diffusion model (≈1–2 GB, minutes per image, unreliable identity
preservation on a phone) and is not included. Because drafts are made only from your pixels, the character's
face, proportions, clothing, colours and accessories stay exactly as uploaded.

## Workflow
1. Characters → **New 2D character** (or **3D from images** / **Import 3D model**, see 3D below).
2. Upload references by view: front (main), side, back, full body, face close-up, detail. Originals are kept
   byte-for-byte; processing uses working copies.
3. **Generate draft** with a style; generate as many as you like; tick two to compare side by side.
4. **Approve** one draft → it becomes a new frozen version. Nothing is approved automatically.
5. Assign the character to one or more channels (explicitly). Videos use the active approved version.
6. Earlier versions stay and can be made active again; the version in use cannot be deleted.

Existing projects keep a copy of the exact version they used.

## 3D
Two separate workflows. Neither one ever handles the other's files.

**A · 3D from reference images** (Characters → **3D from images**, or section A in a character's studio)
- Upload a turnaround sheet (front, side and back side by side on one backdrop). It is split automatically into
  one picture per figure (captions are ignored). Or add single front, side and back pictures.
- Each picture has a role (front / side / back / not used) that you can change; one picture per role.
- **Generate 3D model** runs on the phone. The front and side silhouettes carve a voxel volume (visual hull), a
  smooth surface is extracted (Surface Nets), and your own front/side/back pixels are projected onto it
  unchanged. Output: a textured GLB, validated by the same checks as an imported file.
- With only a front picture, depth is estimated by inflating the silhouette, and the draft says so.
- Drafts are previewed in the 3D viewer. **Use this model** (with confirmation) is the only way a draft
  becomes the character's model. The previous model is kept until then.
- Not reconstructed: hollows no silhouette shows (nose relief, the gap between arm and body when they overlap
  in both views); hidden areas take the nearest view's colours; no skeleton or rig. Best input: an upright,
  symmetrical character in T- or A-pose on a plain background, with views of equal height.
- No AI and no network. Neural image-to-3D models (TripoSR / InstantMesh / TRELLIS class) need a GPU server
  or several GB of weights, so they are not included.

**B · Import a ready-made 3D file**
- GLB, glTF (with embedded data) and VRM (glTF 2.0) files are validated and stored unchanged.
- The file's content decides what it is, not its name: pictures, FBX, OBJ, ZIP and .blend files get a
  specific message (pictures are pointed to workflow A).

**Viewer and use in videos**
- **3D viewer** (Filament, on-device): rotate with one finger, zoom/move with two.
- **Use this view** saves the current angle as a transparent reference image → draft → approve → videos.
- Not supported: rigged/skeletal 3D animation inside the video renderer. In videos a 3D character appears as
  a saved view animated with motion.

## Privacy
All images and models stay in the app's private storage and are never uploaded.
