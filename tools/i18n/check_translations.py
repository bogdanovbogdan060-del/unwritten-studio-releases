#!/usr/bin/env python3
"""Translation completeness check for the Android app.

Fails when:
  * a locale (values-*/strings.xml) lacks a key that the default (values/) has, or has extra keys;
  * format placeholders (%1$s, %2$d …) differ between locales for the same key;
  * a value is empty or still a TODO placeholder;
  * a Spanish/German string is identical to the English one (likely untranslated), unless allow-listed;
  * the Kotlin UI contains hard-coded Cyrillic text (interface text must come from resources);
  * a string used in code (R.string.x) does not exist.
Run from the repository root: python3 tools/i18n/check_translations.py
"""
import glob, os, re, sys
import xml.etree.ElementTree as ET

RES = "app/src/main/res"
LOCALES = ["values", "values-en", "values-es", "values-de"]
# Same in every language on purpose (brand names, units, short technical labels)
SAME_OK = {"expr_neutral", "app_name", "light_studio", "animation_n", "mr_blend_shapes", "engine_system", "engine_system_short", "filter_2d", "filter_3d", "format", "status", "channel_logo", "channel_banner",
           "nav_channels", "logo_and_banner", "open", "no", "style_original", "videos_made", "stage_EXPORT", "stage_THUMBNAIL", "mode",
           "pacing_standard", "step_branding", "ws_branding", "thumb_document", "kind_2d", "kind_3d", "accent_other", "more_app", "detail", "view_detail",
           "more_studios", "version_n", "identity_colour_hex"}  # German uses the same words; hex notation is universal
# Files allowed to contain Cyrillic literals, with the reason
CYRILLIC_OK = {"app/src/main/java/studio/unwritten/app/ui/screens/AppSettings.kt": "greeting shown next to the Bulgarian language option",
               "app/src/main/java/studio/unwritten/app/ui/AppLocale.kt": "each language's name is written in that language"}

def load(folder):
    root = ET.parse(os.path.join(RES, folder, "strings.xml")).getroot()
    return {e.get("name"): (e.text or "") for e in root.findall("string")}

ph = re.compile(r"%\d+\$[sdf]")
problems = []
data = {l: load(l) for l in LOCALES}
base = data["values"]
for l in LOCALES[1:]:
    missing = sorted(set(base) - set(data[l])); extra = sorted(set(data[l]) - set(base))
    if missing: problems.append(f"{l}: missing {len(missing)} keys: {', '.join(missing[:20])}")
    if extra: problems.append(f"{l}: extra keys not in values/: {', '.join(extra[:20])}")
for k in base:
    sets = {l: sorted(ph.findall(data[l].get(k, ""))) for l in LOCALES if k in data[l]}
    if len({tuple(v) for v in sets.values()}) > 1: problems.append(f"placeholders differ for '{k}': {sets}")
    for l in LOCALES:
        v = data[l].get(k)
        if v is not None and (not v.strip() or "TODO_" in v): problems.append(f"{l}: empty/placeholder value for '{k}'")
    for l in ("values-es", "values-de"):
        if k not in SAME_OK and data[l].get(k) == data["values-en"].get(k) and len(re.sub(r"[^A-Za-z]", "", data["values-en"].get(k, ""))) > 3:
            problems.append(f"{l}: '{k}' identical to English ('{data['values-en'][k]}') — untranslated?")

used = set()
for f in glob.glob("app/src/main/java/**/*.kt", recursive=True) + glob.glob("app/src/sherpa/java/**/*.kt", recursive=True):
    src = open(f, encoding="utf-8").read()
    used |= set(re.findall(r"R\.string\.([A-Za-z0-9_]+)", src))
    if f not in CYRILLIC_OK:
        for n, line in enumerate(src.splitlines(), 1):
            for lit in re.findall(r'"(?:[^"\\]|\\.)*"', line):
                if re.search("[Ѐ-ӿ]", lit): problems.append(f"hard-coded Cyrillic text in {f}:{n}: {lit[:60]}")
for k in sorted(used - set(base)): problems.append(f"R.string.{k} is used in code but not defined")

print(f"{len(base)} strings × {len(LOCALES)} locales checked; {len(used)} referenced from code")
if problems:
    print("\n".join(problems)); print(f"FAILED: {len(problems)} problem(s)"); sys.exit(1)
print("TRANSLATIONS COMPLETE")
