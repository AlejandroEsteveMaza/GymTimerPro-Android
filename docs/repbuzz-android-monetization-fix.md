# RepBuzz Android Billing and paywall corrections

**Status: partial; not production-ready.** The original two-query race is covered locally. Targeted review withheld approval because it identified a three-query regression; licensed Play verification is also pending. This follow-up uses `docs/repbuzz-android-monetization-analytics-audit.md` as its source of technical requirements. That file and its diagnostic capture remain in the original worktree.

## Initial state and evidence

| Surface | Evidence |
|---|---|
| Original checkout | `feat/play-store-aso` at `c98a05f`, no staged changes. Existing local app version, formatting, notification, localization and design changes were not moved. Untracked registry, tests, audit and screenshot remained in place. |
| Isolated checkout | `feat/play-billing-paywall` from `develop` at `2fc5f06`. No ASO change was cherry-picked. No reset, clean or destructive restoration. |
| Existing Billing work | The original working tree contained a +146/−49-line acknowledgment recovery change to `PremiumStateRepository.kt`, with an untracked `BillingPremiumStateRepositoryTest.kt`. Import only these Billing changes and verify them independently of other local changes. |
| Google Play | Read-only `GET applications/{package}/tracks/production/releases` returned HTTP 200: `RELEASE_LIFECYCLE_STATE_PUBLISHED`, `4 (1.3)`, active artifact versionCode **4**. Internal returned versionCode **3**, with release name `2 (1.1)`. A release label is not necessarily the artifact version. Neither API response identifies the source commit or proves which acknowledgment code is in the published binary. |

No Play edit, publication, upload, catalog mutation, real purchase, backend or analytics dependency is part of this work.

## Implemented behavior

| Area | Behavior |
|---|---|
| Catalog | Match `premium` and the two configured base-plan IDs (`premium-monthly`, `premium-yearly`), validate all pricing phases and retain the exact eligible `offerId`/token. Select deterministically, annual by default. Refresh on return/retry and refuse checkout if refreshed terms differ from the selected UI snapshot. Loading, full, partial, unavailable and connection-error states are distinct. |
| Paywall | All 15 resource configurations use the actual Pro benefit: no daily limit on rest starts. The selected offer alone determines trial wording, intro phases, recurring price/cadence and cancellation disclosure. Annual savings use published regular recurring prices in the same currency, not trial amounts; no hardcoded price or trial duration. Legacy static copy resources are not rendered by the paywall. |
| Checkout | One pending flow at a time; stop waiting for the UI callback after 90 seconds, reconcile ownership and report uncertainty rather than failure. A known pending purchase does not grant Pro or permit duplicate checkout. After an ambiguous accepted launch, no second checkout starts in that process until the original flow reports an outcome or fresh positive ownership resolves it. An immediate `ITEM_ALREADY_OWNED` rejection opens no flow: clear that waiter and distinguish verified ownership, verified absence and unavailable verification. |
| Ownership | A successful current `SUBS` query returning a qualifying `PURCHASED` product grants Pro; a successful current query without an eligible purchase removes it. Failed or superseded queries remain unknown, including for Restore and `ITEM_ALREADY_OWNED`. A purchase callback can complete independently of an outstanding SDK query; stale results cannot overwrite a newer reconciliation. |
| Acknowledgment | Imported per-token single-flight, retry budget and startup/foreground recovery. A cache I/O failure does not stop entitlement, checkout completion or acknowledgment. Replacement/revoked tokens are rechecked on reconnect before retry. A deferred token gets another attempt when it is rediscovered or when the next refresh/restore starts a recovery cycle. |

## Residual limitations and offline policy

- Keep the last positive Play ownership locally for **up to 24 hours** after verification if Play cannot be queried. At expiration, attempt a bounded Play verification before withdrawing previously granted access. A fresh verified negative clears it; a cached legacy Boolean without a verification timestamp does not authorize offline Pro. A clock moved backwards does not extend offline access on a fresh read. Cache persistence I/O failure retains the in-memory result for the process only.
- Local checkout and ownership checks are not server validation. The app cannot independently know the subscription's exact expiry, its grace/hold state, transaction origin, refunds or account identity when Play is unavailable. Access tracks Play's current ownership snapshot; backward clock changes, cached Play state, reinstall, account switch, and billing transitions still need a license-test run. No signature/server claim is made.
- Acknowledgment needs a running client. A missing callback is bounded; a later foreground/restore check can retry only when a fresh Play snapshot still owns the unacknowledged token. A timeout does not prove that the original SDK request was canceled. Closed-app recovery or a guarantee against automatic refunds requires additional design. Any new server or Play RTDN setup is out of scope.
- **Ownership ordering follow-up:** the previous native review rejected `deb27fc` because an older result without an owned purchase could temporarily remove Pro. Verified absence waits while a newer query is in flight; a newer valid result supersedes it, while a newer failure lets the deferred result apply. Failed queries themselves never infer ownership. Pending evidence may conservatively block checkout without granting or revoking Pro, extending the offline cache, or triggering acknowledgment while absence is deferred. The existing expiry and bounded recheck still apply.
- An offer returned by the client is evaluated against configured plans and its actual phases. Developer-determined creator offers would additionally need explicit app-side targeting before activation. No such campaign was configured or tested.

## Non-billing changes excluded

The original checkout retains its version bump, notification and formatting changes, screen goldens, translations, and ASO records. Two existing test-fixture compatibility edits were selectively copied: the design fixture uses the existing paywall request and routine callbacks, and the paywall copy matrix uses the current info-level request. They do not update promotional assets or reference images.

## Promotional access boundaries

- [Play subscription promo codes](https://support.google.com/googleplay/android-developer/answer/6321495) apply a trial of 3–90 days against the subscription's backward-compatible base plan. An individual code may be redeemed in Google Play. A payment method is required and the base plan auto-renews unless canceled; do not describe this as non-renewing.
- [Subscription offers](https://support.google.com/googleplay/android-developer/answer/12154973) can have longer trial phases on eligible auto-renewing plans. The live catalog did not establish any eligible trial in the audit. Do not select or advertise an offer before confirming its actual phase and the customer's eligibility.
- A prepaid subscription does not auto-renew but is not a verified free creator-access mechanism; no prepaid plan was observed in the audit. A complimentary expiring grant would require a separately approved policy and implementation; it is not available in the shipped app.
- External redemptions should surface through a fresh Play ownership query on launch, foreground or restore. Grant only when Play returns the expected `PURCHASED` subscription; acknowledge a valid unacknowledged purchase. This needs licensed Play testing, not just debug checkout.

## Verification and diagnostic captures

- Imported acknowledgment slice: 29/29 offline JVM/Robolectric tests passed at `74a1107`. Independent review identified four concurrent recovery gaps; the next slice adds probes for those paths and addresses each.
- Offer policy: 5/5 isolated tests passed (paid-only, exact selected offer, conflicting duplicates, ordering and savings). Initial integrated check: 45/45. Full suite and capture run: 72 passed. Final source rerun, including the pending/older-query interleaving probe: **73 passed, 0 failed or skipped** across eight suites (42 Billing, 5 policy, 3 localization and other existing contracts/render tests).
- Localized copy: all **15** resource configurations have the same **12** nonempty billing strings and formatting arguments. English screens were inspected; this is not native-speaker review of every translation.
- [Paid-only fixture](repbuzz-paywall-paid-diagnostic.png): both plans, subscription CTA, regular-price saving, and renewal/cancellation language without a free claim. [Eligible trial fixture](repbuzz-paywall-trial-diagnostic.png): the chosen offer alone shows its one-week fixture phase. Both images are offline Roborazzi renders; prices and offer identities are test fixtures, **not quotes from Play**. No promotional artwork changed.
- Commands: cached Gradle 9.3.1 with `--offline --no-daemon :app:testDebugUnitTest`; render pass additionally used `-Droborazzi.test.record=true -Droborazzi.output.dir=<isolated scratch>/diagnostics`. No Play Billing Lab account or compatible authorized test build was used.
- Native review of `b520d1d` reported an `ITEM_ALREADY_OWNED` checkout lockout and loss of Pro at the offline deadline without an online recheck. That review ended **escalated, not approved**. Two targeted tests reproduced both issues (2 failed on `b520d1d`) before the follow-up fix. The final rerun passed **75/75**, including **44 Billing tests**, with no failures or skips.
- The bounded follow-up after `32c9813` fixed five confirmed review findings. Three Billing probes failed before the patch; after the patch and fixture adaptation, the full suite passed **80/80** across eight suites, including **47 Billing tests**, with no failures or skips. This remains local and simulated evidence.
- The stale-negative follow-up reproduced the temporary loss of Pro in **3/3 tests against `221101b`**. The corrected repository passed **50/50 Billing tests** and **83/83 full offline tests** across eight suites, with no failures or skips. The held-callback probes keep the newer query pending, then deliver confirmed ownership, verified absence, or pending-only ownership. Existing tests also cover an older valid Restore after a newer network failure, expiry without a valid cached entitlement, legitimate revocation, and acknowledgment recovery. All Play responses here came from the injected client, not Play Billing Lab.
- The independent review found a missed pending-purchase safeguard in `f070ac3`. Its probe failed before the correction. The corrected repository treats pending as checkout evidence rather than entitlement evidence; the probe passes in both response orders and checks that a later verified empty result clears the block. The final rerun passed **51/51 Billing and 84/84 full offline tests** with no failures or skips.
- Native review found that a failed newer query could suppress verified revocation and keep an obsolete pending marker. A combined probe reproduced both states on `6f0a6bd`; deferring absence until newer requests resolve passed **52/52 Billing and 85/85 full offline tests**, with no failures or skips.
- **Technical approval:** the independent scoped recheck passed for `6f0a6bd`. The native targeted validator confirmed both intended fixes in `1114b6f`, but rejected the correction: with three overlapping queries, a deferred middle empty result can mask a valid purchase or pending evidence from the oldest response while the newest query is still in flight. These paths were traced in the frozen code but are not covered by the 85 tests. The one correction was consumed; no approval or acknowledgment receipt was issued.

## Changed surfaces and local commits

- `PremiumStateRepository.kt`, its debug counterpart and `PreferencesStore.kt`: ownership freshness, safe checkout/query reconciliation, catalog refresh and acknowledgment recovery.
- `Premium.kt`, `PremiumOfferPolicy.kt`, the paywall dialog/view model/state, and `values*/strings_billing.xml`: selected offer, renewal and savings disclosure, localized copy and differentiated UI states.
- Billing, offer policy, localization and design test fixtures; this report, its two diagnostic PNGs, and `odd/tasks/play-billing-paywall.md`.
- `74a1107` — scoped import of pre-existing acknowledgment recovery and compatibility fixtures.
- `b520d1d` — offer/copy and Billing behavior, localized resources, test fixtures and captures.
- `32c9813` — immediate launch rejection cleanup and online verification at entitlement expiry.
- `deb27fc` — bounded five-finding correction, with **80/80** local tests. Targeted review ended escalated on the stale-negative query regression. See [`odd/tasks/play-billing-paywall.md`](../odd/tasks/play-billing-paywall.md).
- `f070ac3` — ownership ordering prevents an older empty result from revoking Pro.
- `6f0a6bd` — preserves pending checkout safeguards without treating pending as entitlement.
- `1114b6f` — applies deferred verified absence after newer checks fail; final targeted validation escalated the three-query regression.

## Remaining release gates

- Fix and deterministically test the three-query ordering before requesting a production rollout. Keep applicable confirmed ownership and pending evidence distinct from a deferred absence.
- Map production/internal artifacts to their exact source and signing provenance in **Play Console → App bundle explorer**. Confirm that the designated internal test build actually contains the correction before treating it as evidence.
- In **Play Console → Settings → License testing**, confirm a designated account already has access; verify the internal track and opt-in without changing them. On an isolated Play-enabled device, sign in only with that account, use Play Billing Lab and verify that checkout offers a Google test payment method. Stop before checkout if it does not.
- The candidate checkout contains no signed Billing-enabled artifact built from the follow-up commit. APK/AAB files in the original checkout predate this change; the debug APK also uses simulated Billing. To run real tests, provide or identify a signed, Billing-enabled artifact from the exact candidate and explicitly authorize use of an enrolled license-test account on a controlled Play-enabled device. If a matching build is not already available to that account, any new internal-track upload or account enrollment needs separate approval.
- Run paid-only monthly/yearly, cancellation, declined and pending outcomes, acknowledgment after interruption, restore and outside-app redemption; then use Billing Lab for renewal, grace, hold/recovery and expiry. Verify a test revoke/refund only with separate authorization. A debug fake or a pricing fixture does not verify Google Play Billing.
- Do not create a promotion or announce free access until the actual eligible plan, checkout terms, external redemption and lifecycle are verified.
