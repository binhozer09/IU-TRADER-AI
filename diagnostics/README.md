# IU TRADER AI diagnostics

The Android client batches **technical metadata only** to the Vercel endpoint. No screenshots, screen pixels, account details, balances, passwords, browser contents, or personal identifiers are uploaded.

## GitHub storage setup

Configure the following Vercel environment variable for the `iu-trader-ai-cloud` project (Production and Preview as appropriate):

- `GITHUB_DIAGNOSTICS_TOKEN`: a fine-grained GitHub token restricted to this repository, with **Contents: Read and write** permission only.

Optional:
- `GITHUB_DIAGNOSTICS_REPO`: defaults to `binhozer09/IU-TRADER-AI`.

Redeploy the Vercel project after setting the variable. The token stays on the server and is never embedded in the APK.

Incoming batches are stored as individual JSON files under `diagnostics/inbox/YYYY/MM/DD/`. Files contain only whitelisted app diagnostics such as frame dimensions, frame counts, sampled pixels, candle counts, analysis status, and error categories. The endpoint is rate-limited.
