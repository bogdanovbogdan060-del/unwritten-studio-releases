# Error codes

| Code | Stage | Meaning | Recovery |
|---|---|---|---|
| E-LLM-001 | text stages | No language model installed | Install a model in AI Model Manager |
| E-LLM-002 | text stages | Model failed to load (damaged file or memory) | Verify/reinstall model, close apps; auto-retry |
| E-LLM-003 | any LLM call | Output unusable after retries with stricter instructions | Auto-retry; try another model |
| E-LLM-004 | any LLM call | Native generation failure / prompt exceeds context | Auto-retry |
| W-RES-001 | research | Offline — research used local material only | Connect, or add notes |
| E-RES-002 | research/verification | Not enough acceptable sources or usable claims | Add notes / refine topic |
| E-RES-003 | research | HTTP failure from a provider (others continue) | Automatic |
| E-SCR-001 | script QC | Script too short after review | Auto-retry |
| E-TTS-001 | narration | No speech engine available | Install voice data / Kokoro |
| E-TTS-002 | narration | A sentence failed to synthesise | Auto-retry; check offline voice data |
| E-REN-001 | render | Encoder failure on a segment | Auto-retry; 720p fallback |
| E-REN-002 | render | Mux of segments + audio failed | Auto-retry |
| E-REN-003 | render | Final MP4 missing/empty | Auto-retry |
| E-QA-001 | final QC | Critical defect remains after automatic repair | Project preserved; see quality report |
| P-RES-001 | any heavy stage | Thermal throttling — paused until cool | Automatic resume |
| P-RES-002 | any heavy stage | Battery low and not charging — paused | Connect charger |
| P-RES-003 | LLM stages | Not enough free RAM — paused | Close apps |
| E-RES-004 | narration/mix/render | Not enough free storage | Free space |
| E-USR-001 | start | Monthly quota reached | Admin raises quota |
| E-CAN-001 | any | Cancelled by user | — |
| E-INT-001 | any | Unexpected internal error (stack trace in log) | Auto-retry; report |
