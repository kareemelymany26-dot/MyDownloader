# Lite parallel download change

- Lite now opts into aggressive small-file parallelism.
- When HTTP byte-range requests are supported, the downloader schedules up to 13 workers, limited by the number of independently schedulable 128 KiB blocks.
- Files smaller than one 128 KiB block cannot use 13 independent range workers with the current block scheduler.
- If range requests fail after probing, the existing safe single-stream fallback is retained; partial adaptive data is discarded before restart.
- Completion still requires all blocks to be marked DONE and the part-file length to match the expected total before atomic finalization.
- Full keeps the previous adaptive policy because the new flag defaults to false and is enabled only for the `lite` flavor.

Build/tests were not run in this environment because no Gradle executable or Gradle wrapper is present in the supplied project archive.
