# Architecture
- Keep audio transcription limited to a monophonic soprano line; infer lower voices separately in SopranoHarmonizer so extraction and composition cannot be confused.
- Preserve detected pauses on a shared timeline, including leading/trailing rests, so all four parts remain aligned in playback and export.
- Store harmony provenance with each separation; default missing provenance to false so older saved arrangements remain readable.
- Keep core music logic independent of Android and test it with standalone Java checks so musical regressions can be verified without a device.
- Lower voices are found by AI (SopranoAiHarmonizer) with SopranoHarmonizer as per-note fallback; never trust AI output without the hard-rule check (order, ranges, gaps), and never let it alter soprano pitches or timing.
