# Character identity (source of truth)

Code: `core/src/main/kotlin/studio/unwritten/core/character/Identity.kt` and the identity section of
`CharacterLibrary.kt`.
UI: `app/src/main/java/studio/unwritten/app/ui/screens/IdentitySection.kt`, in Character Studio.
Tests: `core/.../IdentityTest.kt`, `CharacterDeviceTest.identityLockKeepsTheApprovedCharacterUnchanged`,
`AppUiTest.identityLockInStudio`.

## Storage

```
<character>/identity/
  files/<sha256>.<ext>    write-once copies (read-only), named by their SHA-256
  rev_0001.json           revision 1 (write-once, read-only)
  rev_0002.json           ...
```

- **Locking** is an explicit, confirmed action on an approved version. It copies two kinds of files, **byte for byte**:
  - that version's images (`APPROVED_IMAGE`), checked against the SHA-256 recorded at approval;
  - the original uploaded reference files (`ORIGINAL_REFERENCE`).
  Existing files are never moved, rewritten or deleted.
- **Every later change is a new revision:**
  - the exact palette (`#RRGGBB` with a name);
  - the visual checklist;
  - a close-up reference image (`CLOSE_UP`);
  - another approved version becoming the locked one;
  - unlocking.

  Earlier revisions and their files stay.
- **Revision files are the authority.** `character.json` carries a copy for convenience. If the two differ (for
  example, after an older app version rewrote `character.json` without the identity), the revision files win.
  Ordinary library updates cannot change the identity; the attempt fails with `identity_locked`.

## Protections while locked

| Action | Behaviour |
|---|---|
| Approve a new draft | Creates the version. The locked version stays in use for videos. |
| Use another version in videos | Needs confirmation. The lock itself does not change. |
| Delete the locked version | Refused |
| Delete the character | Refused until the identity is explicitly unlocked |
| Replace or remove a working reference | Allowed. The identity keeps its own copies. |
| "Check files" | Re-hashes every identity file, every revision file and the locked version's images |

## Lineage

These all record an `IdentityLink` with the character id, revision, approved version and SHA-256 of the revision file:
- 2D drafts and approved versions;
- 3D model drafts and imported or generated models.

A character can follow another character's locked identity (`identitySource`), for example a 3D character made from
the approved 2D one. Its models then link to that identity.

## Extending (later phases)

New kinds of identity material are added as new `IdentityFileRole` values and stored through the same write-once path.
Examples: orthographic sheet views, layered 2D parts, reference renders of an approved 3D model.

Any new asset type (layered rigs, production GLBs) records an `IdentityLink` the same way. No migration is needed:
every new field is optional, so records without them load unchanged.
