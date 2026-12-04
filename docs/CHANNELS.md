# Channels

A channel is an **internal workspace of UNWRITTEN STUDIO**. Creating one creates a local folder on the device.
It does **not** create a YouTube channel, a Google account or a Brand Account. There is no sign-in, no OAuth
and no redirect to YouTube or Google, and no credentials are asked for. Finished videos are exported to the
gallery, and the user uploads them wherever they like.

UNWRITTEN STUDIO opens directly on **My channels** — no profile picker and no PIN. Each channel has its own
identity, branding, characters, voices, content brief, production defaults, projects and history. There is no
limit on the number of channels other than storage.

## Creating a channel (7 steps)
1. **Identity** — name, description, category/niche, logo, banner, content language.
2. **Branding** — brand colour (watermark), watermark text, line above the title, logo placement
   (top right / top left / bottom right), logo on/off, subtitle size, opening title card, end card,
   preferred thumbnail style.
3. **Character** — a character from the Character Library, the built-in presenter, or none.
4. **Voice** — engine, voice and speed for the content language, with preview.
5. **Content** — subjects, audience, storytelling style, tone, length, pacing, research instructions,
   writing instructions (combined into the writer's brief for every video).
6. **Production** — resolution, burned-in subtitles, music, sound effects, review passes, presenter frequency.
   Videos are 16:9; vertical video is not supported, so no aspect-ratio option is shown.
7. **Review** — every section with an Edit link; **Create channel** creates it (locally).

Every option shown is used by the production pipeline; nothing is decorative.

## Workspace
Overview · Video projects · Character · Voice · Branding · Content · Production · History, plus
Duplicate and Delete. Edits are saved explicitly (logo/banner uploads at once).

## Active channel and switching
The active channel is always shown at the top of every screen. Tapping it lists all channels; choosing one
switches the whole app to that workspace at once (same screens, that channel's data). The choice is stored and
survives restarts. Projects, Queue, Characters, New video and the studios show only the active channel's data.
Opening another channel's project or character (for example from an old link) shows which channel it belongs to
and a **Switch to …** button instead of the content, so nothing can be changed or deleted across channels.

## What belongs to a channel
| Data | Owner |
|---|---|
| Projects, scripts, research, thumbnails, rendered videos, production history | `project.settings.channelId` |
| Characters (references, drafts, approved versions, 3D models and drafts) | `character.ownerChannelId` |
| Logo, banner, voices, brief, branding and production defaults | the channel's own folder |

New content always goes to the active channel. A character can be the default only of the channel that owns
it. The repository refuses anything else (`ChannelRepository.assignCharacter`, `ProjectFactory`).

## Migration from earlier versions (non-destructive)
Run on every start (`core/channels/Workspaces.separate`); it only changes data that has no valid owner and
never deletes anything:
- Projects made before channels existed go to the first channel (the migrated original setup).
- A character used by several channels stays with the first. Every other channel gets its own copy and is
  re-pointed to it, so editing one channel's character can never change another channel's videos.
- Characters no channel uses go to the active channel.
- Projects and characters of a deleted channel move to the active channel.
Earlier versions also had an optional "YouTube URL" field and an "Open on YouTube" button. Both are removed;
a stored URL is left untouched in the channel file and is not used.

## Isolation and safety
- Channels are identified by a stable id (`ch_…`), never by name.
- A new video copies the channel's voice, brief, branding, pacing and the **approved character version**
  into the project with a channel snapshot, so later edits or deletions never change existing projects.
- Deleting a channel removes only its own settings, logo and banner. Its projects, finished videos and
  characters are kept and move to the channel that becomes active (the confirmation dialog says so).
- **Duplicate** copies settings, logo and banner under a new id (no projects). The channel's character is
  copied as a separate character owned by the new channel.
- The interface language never changes a channel's content language, voices or projects.
