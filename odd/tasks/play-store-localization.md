# Google Play localized promotional delivery
Objective: prepare and safely publish the approved 15-language listing batch.
Branch: feat/play-store-localization; route: inline; runner: Python unittest; delivery: single coherent automation commit with tests/docs, followed by task-record commit; direct integration into develop then main explicitly requested.

## Specs
S1. "Utiliza las 75 imágenes ya validadas, sin regenerarlas ni modificar su contenido visual." Sources: the two directories in L1; verify hashes, 15 unique locales and five ordered scenes, using original Spanish files.
S2. "Adapta únicamente las dimensiones a un formato compatible con Google Play, mediante escalado proporcional y márgenes si fuera necesario. Conserva los originales intactos." Output: opaque 1080 × 1920 images; proportional fit, no crop.
S3. "Implementa la subida mediante Google Play Developer API, utilizando la autenticación temporal que ya hemos configurado." Use the authorized service account, ephemeral impersonated tokens, no private keys.
S4. "Como actualmente solo existe la ficha inglesa, prepara las otras 14 localizaciones con los títulos y descripciones traducidos, aprovechando los metadatos existentes de iOS y adaptándolos a Google Play." Validate locale codes and text limits; preserve unrelated listing fields.
S5. "Conserva el inglés como idioma principal."
S6. "Comprueba que las 15 localizaciones tienen sus cinco imágenes correspondientes, en el orden correcto."
S7. "Prepara todos los cambios en una única edición, valida las 15 fichas y las 75 imágenes y verifica que no haya conflictos con cambios pendientes." "Respecto al Resumen de publicación, yo comprobaré manualmente si hay otros cambios sin enviar o en revisión. No interpretes la captura anterior como una confirmación de que no existen." "Cuando te confirme que no hay conflictos, podremos confirmar la edición completa." Stage and validate first; do not commit before that separate manual confirmation.
S8. "No modifiques versiones, binarios, suscripciones ni otros apartados de la aplicación."
S9. "No te detengas por el marco de iPhone ni por diferencias visuales entre iOS y Android. Esta decisión ya está tomada."
S10. "Quiero que el sistema de subida quede implementado de forma reutilizable para futuras actualizaciones."
S11. "Al terminar, dame un resumen de los idiomas configurados, las imágenes subidas, el estado de Google Play y los archivos modificados en el proyecto."
S12. "Mantén activada la publicación gestionada y no publiques los cambios para los usuarios todavía." Do not change that setting; commit also requires explicit operator confirmation of managed publishing.

## Tasks
- T1 [S1,S2,S4,S5,S9,S10] inline, completed: 75 images and 15 metadata sets prepared; code/tests/docs commit 797de03; no writer trigger.
- T2 [S3,S5,S6,S7,S8,S10,S12] inline, completed: separate edit ownership from Console clearance; explicit commit-only human gates, independent probes passed; commit 797de03. Risk: item 2 (token handling), item 4 (concurrent edits).
- T3 [S6,S7,S11,S12] inline, completed: remote commit and post-verification confirmed 15 localized listings and 75 ordered hashes; en-US default preserved. User subsequently reported the batch in review. Managed publishing not changed; tooling commit 797de03.

## Log
L1. Original request:
> Vamos a continuar con la automatización de Google Play utilizando las imágenes promocionales que ya tenemos.
>
> He decidido reutilizar las 75 imágenes originales de Apple, aunque muestren un iPhone. No quiero volver a discutir su fidelidad visual ni generar capturas Android.
>
> **Archivos originales:**
> - `/Users/alejandroestevemaza/Code/GymTimerPro/fastlane/frameit/results/repbuzz-es`
> - `/Users/alejandroestevemaza/Code/GymTimerPro/fastlane/frameit/results/repbuzz-remaining-20261114T145150Z`
>
> **Objetivo:**
> Automatizar la subida de las cinco imágenes por idioma a Google Play, para los 15 idiomas de RepBuzz.
>
> **Instrucciones:**
>
> 1. Utiliza las 75 imágenes ya validadas, sin regenerarlas ni modificar su contenido visual.
> 2. Adapta únicamente las dimensiones a un formato compatible con Google Play, mediante escalado proporcional y márgenes si fuera necesario. Conserva los originales intactos.
> 3. Implementa la subida mediante Google Play Developer API, utilizando la autenticación temporal que ya hemos configurado.
> 4. Como actualmente solo existe la ficha inglesa, prepara las otras 14 localizaciones con los títulos y descripciones traducidos, aprovechando los metadatos existentes de iOS y adaptándolos a Google Play.
> 5. Conserva el inglés como idioma principal.
> 6. Comprueba que las 15 localizaciones tienen sus cinco imágenes correspondientes, en el orden correcto.
> 7. Prepara una única edición de Google Play, valida todos los cambios y confírmala únicamente si el lote completo supera las comprobaciones.
> 8. No modifiques versiones, binarios, suscripciones ni otros apartados de la aplicación.
>
> No te detengas por el marco de iPhone ni por diferencias visuales entre iOS y Android. Esta decisión ya está tomada.
>
> Si Google Play rechaza algún recurso por un requisito técnico obligatorio, informa del error concreto.
>
> Quiero que el sistema de subida quede implementado de forma reutilizable para futuras actualizaciones.
>
> Al terminar, dame un resumen de los idiomas configurados, las imágenes subidas, el estado de Google Play y los archivos modificados en el proyecto.

L2. Source audit already observed 75 validated manifest entries, original Spanish hashes matching, 70 other images; source dimensions 1290 × 2796. Preserve all pre-existing dirty app files.
L3. Official API documentation: one open edit per principal; insert invalidates a previous edit. Console changes or another commit invalidate all edits. API does not enumerate edits. Commit must explicitly use ERROR_IF_IN_REVIEW; never retry a rejected commit with weaker settings. These are operational checks, not visual-fidelity gates.
L4. Observed RED: five missing-module errors before implementation. GREEN: eight Python offline tests passed. Local prepare succeeded at build/play-store/approved-v1: 75 opaque sRGB 1080 × 1920 PNGs and 15 localized text sets; subsequent hash/decode validation passed. Source integrity checks passed, originals were read-only. Temporary IAM token acquisition with androidpublisher scope succeeded; token was never printed/persisted. No Play edit was created and no images/texts uploaded.
L5. Independent verifier: 11 isolated probes, ten passed, one CLI blocker: stage silently ignored --metadata. One correction batch rejects incompatible options before dispatch and adds regression tests. Recheck is restricted to this blocker and direct regressions. Real API publication proof remains pending, not simulated by mocks.
L6. Native review mode is on. Assessment unavailable due undeclared untracked inventory and pre-existing unrelated dirty app files; no review/approval is claimed. No commit, push or merge performed. Delivery strategy must be resolved before committing the >400-line implementation. Remote continuation awaits confirmation that no previous service-account edit or unrelated pending Console work needs preservation; user was asked and has not yet answered.
L7. Bounded independent recheck resolved the CLI blocker: original failing probe passed, 17 incompatible-option cases rejected before dispatch/auth, valid prepare metadata still forwarded. Parent reran the original failing probe successfully, then all ten feature tests passed. Verifier scratch directory was removed. No remote edit/upload/commit occurred. Generated images and adapted metadata remain under build/play-store/approved-v1 (ignored by Git). Pending question remains exclusive access, not visual fidelity.
L8. User scope clarification (2026-11-15), verbatim:
> Quiero aclarar el alcance de la automatización de Google Play.
>
> No se trata solamente de subir las 75 imágenes. También debemos crear automáticamente las 14 fichas de idiomas que faltan y completar sus metadatos, igual que hicimos con App Store Connect.
>
> Ya tenemos preparados los textos y las 75 imágenes en `build/play-store/approved-v1/`.
>
> El objetivo es que Google Play tenga 15 idiomas correctamente configurados, cada uno con:
>
> - Nombre de la aplicación: RepBuzz.
> - Descripción breve traducida.
> - Descripción completa traducida.
> - Cinco imágenes promocionales correspondientes a ese idioma.
>
> Conserva `en-US` como idioma predeterminado. Reutiliza los textos preparados, comprobando que las traducciones sean adecuadas para Google Play y cumplan sus límites de caracteres.
>
> Utiliza Google Play Developer API para crear las fichas que faltan y actualizar la existente cuando corresponda. No quiero hacer este proceso manualmente.
>
> Prepara todos los cambios en una única edición, valida las 15 fichas y las 75 imágenes y verifica que no haya conflictos con cambios pendientes.
>
> Respecto al Resumen de publicación, yo comprobaré manualmente si hay otros cambios sin enviar o en revisión. No interpretes la captura anterior como una confirmación de que no existen.
>
> Cuando te confirme que no hay conflictos, podremos confirmar la edición completa. Mantén activada la publicación gestionada y no publiques los cambios para los usuarios todavía.
>
> No regeneres imágenes, no repitas traducciones que ya están preparadas ni modifiques binarios, suscripciones u otros elementos de la aplicación.
>
> Quiero que este proceso quede automatizado también para futuras actualizaciones de RepBuzz.
L9. Staging is now explicitly authorized while the user checks Console. Earlier user confirmed the previous temporary edit was deleted. No assertion of Console clearance is inferred from that. Preflight ownership guard remains; commit requires separate conflict-clearance and managed-publishing assertions.
L10. New commit-boundary RED observed (one failure, three errors before implementation); GREEN: eleven feature tests passed. Independent probes found no new blocker: missing confirmations stop before transaction/auth, commit-only options reject non-commit actions; fake stage performed 14 PUTs + one PATCH + 75 uploads without commit. Added two verifier regression tests and observed both pass; scratch removed. Real preflight succeeded: one edit, baseline en-US only, default en-US, two existing phone screenshots. Stage launched as background shell sh_1dfd2693d001jx7lAB7S3AV4si; no commit invoked. State is retained at build/play-store/transaction.json. Console pending/review clearance remains unconfirmed by design.
L11. Stage exited HTTP 503 UNAVAILABLE. A bounded read-only snapshot of that same retained edit succeeded: all 15 metadata triples match the prepared batch; 75 image SHA-256 values match in order; en-US remains default. Local audit of the real snapshot also confirmed unchanged video/other listing fields, non-phone graphics, details, tracks, APKs and bundles. No write was replayed. One reconciliation command (`verify`) also returned HTTP 503; no more automatic retries. State remains staging, not validated or committed. Snapshot/audit saved at build/play-store/recovery-readback.json and recovery-audit.json. API edit expiry reported 2026-11-15T17:26:29Z. Remote validation and explicit user Console clearance are both pending. No managed-publishing setting was touched; no user-visible publication occurred.
L12. User authorized validation-only retries (maximum four attempts, 2/5/10-second waits only on HTTP 503), never commit; expired edits may only be reconstructed after concurrent/foreign-work checks. GET of the exact retained edit confirmed it still exists and expires 2026-11-15T17:26:29Z. POST edits.validate succeeded on attempt one; no waits/retries needed. State now validated; saved validation-liveness.json and validation-attempts.json. No image/text was regenerated or reuploaded; no edit created, committed, or published. Console clearance and managed-publishing confirmation remain manual prerequisites to any later commit.
L13. Validation-only request (2026-11-15), verbatim:
> Las 75 imágenes y los textos ya están correctamente preparados dentro de la edición temporal.
>
> El error 503 parece temporal de Google. No necesitamos repetir las subidas.
>
> Comprueba que la edición sigue vigente y reintenta únicamente la validación remota, con reintentos limitados y espera progresiva entre errores 503.
>
> No vuelvas a generar imágenes, traducir textos ni crear otra edición mientras la actual siga siendo válida.
>
> Si la validación es correcta, infórmame y conserva la edición preparada. No la confirmes todavía.
>
> Si caduca, utiliza el lote local validado para reconstruirla, pero primero comprueba que no haya ediciones concurrentes ni cambios ajenos.
>
> Yo comprobaré los cambios pendientes en Google Play Console y te confirmaré cuándo puedes realizar el commit.
L14. Commit authorization (2026-11-15), verbatim:
> He comprobado el Resumen de publicación de Google Play Console.
>
> No aparecen cambios pendientes de enviar, en revisión ni listos para publicarse. La publicación gestionada está activada.
>
> Te autorizo a completar la operación.
>
> Utiliza la edición que ya tenemos validada, sin repetir las subidas. Comprueba que sigue vigente y confirma los cambios mediante Google Play Developer API.
>
> Utiliza `changesInReviewBehavior=ERROR_IF_IN_REVIEW` para evitar cancelar cualquier revisión concurrente.
>
> Si aparece algún conflicto o la edición ha caducado, detente y comunícamelo.
>
> Después de confirmar, verifica el resultado de las 15 fichas localizadas y sus 75 imágenes, e indícame el estado de revisión en Google Play.
>
> No publiques manualmente los cambios para los usuarios. Mantén activada la publicación gestionada.
L15. GET confirmed retained edit still valid; existing CLI commit repeated full remote comparison and edits.validate, then committed once using ERROR_IF_IN_REVIEW. Commit accepted at 2026-11-15T15:49:14.494111Z; transaction.json status committed. GET on closed edit returned HTTP 400 FAILED_PRECONDITION "This edit has already been successfully committed, please create a new Edit." For the authorized post-commit verification, created one read-only snapshot: 15 locales, five matching image hashes each (75 total), all metadata exact, en-US still default, no errors. Snapshot received only GETs after creation and was not committed; retained verification-state.json for future ownership coordination. post-commit-audit.json holds actual result. No uploads repeated, no private keys, no binary/track/subscription or managed-publishing mutation, no manual publication. API does not expose exact metadata review state; browser has no authenticated Console session available, so do not claim "in review" or approval. User-owned publication remains separate.
L16. User Git integration authorization, verbatim: "perfecto, pues integra los acmbios en develop y luego main". Earlier Git closure request also authorized pushing both official branches and excluding unrelated features, credentials and generated artifacts. No store operations are part of Git closure.
L17. Commit 797de03 contains exactly five automation/test/README files (753 lines), kept as one coherent transactional workflow with its tests rather than split by file type. Prior test and live API evidence stands; no tests/captures/uploads repeated. Remote develop/main initially had identical source trees despite different histories; the earlier history-only claim of unrelated net changes was incorrect. GitHub API confirmed zero workflows and zero active push webhooks; no active Git hooks found. Existing iOS metadata JSON is tracked in the sibling repository. All dirty Android application files remain excluded.
L18. Candidate review was explicitly granted through the native question. Four immutable-tree reviews completed; native closure approved with no correction and acknowledgement confirmed authority burned. Non-blocking observations only: unused urllib.parse import; additional preparation/commit-failure regression coverage; no automatic partial-stage resume path. These remain informational, not new tasks or reasons to reopen unchanged content. A separate clean worktree isolates integration from the original checkout's unrelated dirty app files.
