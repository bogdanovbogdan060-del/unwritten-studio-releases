# Unified 2D/3D Character Studio (Phase D)

Code: `core/.../character/IdentityReview.kt`, `CharacterLibrary` (`approve(…, review)`, `reviewData`, `lineage`,
`effectiveIdentity`), `app/.../ui/screens/IdentitySection.kt` (`IdentityReviewDialog`, lineage warnings).
Tests: `core/.../UnifiedStudioTest.kt`, `AppUiTest.identityReviewBeforeApproval`.

## Identity review before approval
When a draft is approved and a locked identity applies (the character's own, or the one it follows), the
approve dialog becomes a review. It shows:
- the draft next to the locked version's image;
- every checklist point, as a checkbox;
- how each exact palette colour appears in the draft:
  - the smallest CIEDE2000 ΔE to any colour in the draft;
  - the share of visible pixels within ΔE 5;
  - a verdict: exact (≤ 2), close (≤ 5) or missing.

Approve stays disabled until every point is confirmed. The core library enforces the same rule, so approval is
refused (`identity_review_needed`) without a review that:
- confirms every point;
- refers to the current revision.

The review is stored with the version (`CharacterVersion.review`). Characters without a locked identity or
without a checklist approve as before.

## Derived 3D snapshots
- **Marking.** "Use this view" snapshots are marked `fromModel`. Older snapshots are recognised by the name the app
  gave them, and the Studio labels them as derived.
- **Drafts.** New drafts use only the original drawings, unless "Also use the 3D model snapshots" is switched on.
  A character whose only references are snapshots still uses them.

## Stale lineage
Each recorded `IdentityLink` (on drafts, versions and models) is checked against the current identity. A warning is
shown when any of these happened:
- the identity was revised (palette, checklist, close-up);
- the source of truth moved to another version;
- the identity was unlocked;
- the identity no longer exists.

## Library badges
Each character in the library shows:
- its approved version;
- "identity locked";
- "follows X";
- "identity changed", when its approved version or model was made from an older state of the identity.
