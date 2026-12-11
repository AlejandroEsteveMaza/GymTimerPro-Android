# RepBuzz Android Billing and paywall corrections
Branch `feat/play-billing-paywall`, baseline `develop` `2fc5f06`. Delivery `ask-on-risk`; forecast ~1,000 authored lines plus localized resources. Cached Gradle 9.3.1, Android Studio JBR, `:app:testDebugUnitTest --offline --no-daemon`.

## Specs

- S1. “Conserva íntegramente el trabajo existente.” Preserve the original checkout and selectively integrate verified Billing changes. “Identifica la versión real del artefacto publicado mediante consultas de lectura o evidencia de App Bundle Explorer, si está disponible.”
- S2. “Correspondencia exacta entre la oferta anunciada y el token utilizado en checkout.” “Mostrar prueba gratuita únicamente cuando la oferta seleccionada y disponible incluya realmente una fase gratuita aplicable.” “Calcular dinámicamente el ahorro anual respecto a doce mensualidades.” Paywall keeps annual default, localized UI and verified unlimited rests as the benefit.
- S3. “No mantengas indefinidamente «Loading price...» después de una consulta fallida.” “Un timeout de interfaz no significa necesariamente que una compra haya fallado; evita duplicar intentos mientras su resultado siga sin resolverse.”
- S4. “Diferenciación entre propiedad verificada, ausencia verificada y estado desconocido.” “No conceder acceso a compras pendientes o inválidas.” “Una consulta fallida no debe mostrar falsamente «No purchases to restore» ni una restauración exitosa.” Keep acknowledgment recovery and document offline/server limitations.
- S5. “Conserva el límite diario de 16 descansos.” Test offers, catalog, checkout, recovery, ownership/restore, and lifecycle regressions. Use Play Billing Lab only with authorized license account and compatible build.
- S6. “No crees ofertas ni promociones todavía.” Preserve review, managed publishing, catalog, prices, graphics, ASO, app identity and existing work. No backend, analytics SDK, real purchase, upload or publishing.
- S7. `docs/repbuzz-android-monetization-fix.md` records evidence, changes, tests, capture, limits, actions and commits. “No declares la actualización lista para producción si todavía existen escenarios críticos de compra sin verificar.”

## Tasks

- T1 [S1,S4,S5] inline, completed for the imported acknowledgment baseline: `74a1107`, isolated GREEN 29/29, all four scoped rechecks confirmed on `b520d1d`. Risk: item 4 (concurrent acknowledgment jobs).
- T2 [S2–S5] inline, partial: `b520d1d`, `32c9813`, `deb27fc`; final offline suite GREEN 80/80. The targeted validator confirmed all five original criteria but found an introduced stale-negative race; the single correction was consumed and `review-ca5be2e235554d80` ended escalated, not approved. Risk: items 2 and 4 (entitlement and purchase concurrency).
- T3 [S1,S5–S7] inline, report and two isolated diagnostic captures delivered in `b520d1d` and updated through `deb27fc`; production verification remains partial because licensed Play tests and exact published source provenance are unavailable.

## Log

L1. Original request:

# RepBuzz Android — Corrección de Google Play Billing y paywall

## Contexto

Utiliza como fuente de verdad técnica:

`docs/repbuzz-android-monetization-analytics-audit.md`

Los metadatos ASO de las 15 localizaciones están enviados a revisión y la publicación gestionada está activada.

Implementa las correcciones prioritarias de monetización en una rama independiente, sin interferir con la revisión de Google Play.

## 1. Estado real del repositorio

Antes de realizar cambios:

- Identifica la rama, HEAD, cambios locales preexistentes y archivos no versionados.
- Conserva íntegramente el trabajo existente.
- No utilices reset, clean, restauraciones ni sobrescrituras destructivas.
- Identifica las mejoras de reconocimiento de compras que la auditoría encontró sin integrar en HEAD.
- Comprueba qué implementación corresponde a la versión publicada y qué cambios solo existen localmente.
- Identifica la versión real del artefacto publicado mediante consultas de lectura o evidencia de App Bundle Explorer, si está disponible.

Integra cuidadosamente las mejoras preexistentes que sean necesarias y estén verificadas.

## 2. Corrección del paywall

Inspecciona `PaywallDialog.kt`, `PaywallViewModel.kt`, `PremiumStateRepository.kt`, modelos del paywall y recursos localizados.

La auditoría confirmó:

- Producto `premium`.
- Plan base mensual `premium-monthly`.
- Plan base anual `premium-yearly`.
- Ambos activos y autorrenovables.
- La API no devolvió ofertas de prueba gratuita.

Implementa:

- Selección inequívoca de producto, `basePlanId`, `offerId` y offer token.
- Correspondencia exacta entre la oferta anunciada y el token utilizado en checkout.
- Interpretación dinámica de las fases de precio.
- Mostrar prueba gratuita únicamente cuando la oferta seleccionada y disponible incluya realmente una fase gratuita aplicable.
- Eliminar mensajes incondicionales de dos semanas gratis y de ausencia de pago inmediato.
- Para un plan de pago sin prueba, mostrar CTA de suscripción, precio y periodicidad.
- Mostrar junto al CTA las condiciones de renovación y cancelación.
- No hardcodear precios ni duración de pruebas.
- Mantener la selección anual inicial cuando esté disponible.
- Calcular dinámicamente el ahorro anual respecto a doce mensualidades.

Referencia comercial española:

Título: Entrena sin límites diarios

Descripción: Continúa tus entrenamientos sin el límite diario de 16 descansos entre series.

Beneficio principal: Descansos entre series ilimitados.

Referencia inglesa:

Title: Train without daily limits

Description: Keep training without the daily limit of 16 inter-set rests.

Main benefit: Unlimited rest starts between sets.

No anunciar rutinas, historial o estadísticas como ventajas exclusivas de Pro.

Conserva el estilo visual existente y adapta correctamente las 15 localizaciones.

## 3. Estados de carga y compra

Implementa estados diferenciados para:

- Cargando productos.
- Catálogo disponible.
- Catálogo parcial.
- Error de conexión.
- Productos no disponibles.
- Compra en curso.
- Compra pendiente.
- Compra cancelada.
- Compra confirmada.
- Compra fallida.

No mantengas indefinidamente «Loading price...» después de una consulta fallida.

Añade reintento y recuperación.

Evita que la interfaz quede bloqueada si BillingClient no devuelve el callback esperado.

Implementa una espera acotada y reconciliación segura de compras. Un timeout de interfaz no significa necesariamente que una compra haya fallado; evita duplicar intentos mientras su resultado siga sin resolverse.

Asegura que las operaciones terminan adecuadamente incluso cuando falla la persistencia del estado local.

## 4. Robustecimiento de Google Play Billing

Corrige los problemas identificados en la auditoría:

- Conexión y reconexión robustas.
- Actualización de catálogos parciales u obsoletos.
- Selección determinista de planes y ofertas.
- Procesamiento idempotente de compras.
- Validación del estado PURCHASED y de los productos esperados.
- Revisión de los mecanismos de verificación existentes.
- No conceder acceso a compras pendientes o inválidas.
- Reconocimiento de compras mediante `acknowledgePurchase`.
- No reconocer compras pendientes.
- Reintentos seguros ante errores de reconocimiento.
- Recuperación de compras sin reconocer al iniciar o regresar a la aplicación.
- Reconciliación de compras adquiridas fuera de la aplicación.
- Tratamiento correcto de restauración y ITEM_ALREADY_OWNED.
- Diferenciación entre propiedad verificada, ausencia verificada y estado desconocido.
- Política offline documentada y acotada que preserve el acceso de compradores legítimos.
- Tratamiento correcto de renovación, caducidad, reembolso, periodo de gracia y account hold según la información proporcionada por Google Play.

Una consulta fallida no debe mostrar falsamente «No purchases to restore» ni una restauración exitosa.

No declares una compra validada por el servidor si únicamente existe comprobación local.

Documenta las limitaciones de una implementación sin backend y los escenarios que podrían requerir verificación adicional o reconocimiento en servidor. No construyas un backend en esta tarea.

## 5. Pruebas

Añade o consolida pruebas que cubran:

- Plan de pago sin oferta.
- Oferta gratuita aplicable.
- Cambio entre mensual y anual.
- Varias ofertas para un mismo periodo.
- Catálogo vacío, parcial u obsoleto.
- Error de conexión y reintento.
- Compra correcta.
- Compra pendiente.
- Cancelación.
- Pago rechazado.
- Reconocimiento correcto.
- Fallo temporal de reconocimiento.
- Recuperación después de reiniciar la aplicación.
- Fallo de escritura de caché.
- Timeout sin callback y reconciliación posterior.
- Restauración sin compras.
- Restauración con error de conexión.
- Restauración de un comprador legítimo.
- Renovación.
- Caducidad.
- Cambio de cuenta.
- Reembolso o revocación.

Ejecuta las pruebas existentes y las nuevas pruebas de regresión contra la implementación real o adaptadores inyectables.

Conserva el límite diario de 16 descansos.

Si existe una cuenta de licencia de prueba autorizada y una compilación compatible con Google Play Billing, realiza las pruebas mediante Play Billing Lab.

No utilices el repositorio de compras simulado de una compilación DEBUG como evidencia de funcionamiento de Google Play Billing real.

No realices compras con dinero real ni subas nuevas compilaciones sin autorización.

## 6. Acceso promocional para microinfluencers

No crees ofertas ni promociones todavía.

Comprueba que la implementación corregida podrá reconocer un canje externo legítimo de Google Play, reconciliar el derecho de acceso y reconocer la compra cuando corresponda.

Documenta las condiciones de los códigos promocionales y las alternativas sin renovación automática que estén realmente disponibles.

No prometas acceso gratuito sin renovación automática si el mecanismo seleccionado no lo permite.

## 7. Restricciones

- No modificar ni cancelar la revisión ASO.
- No modificar la publicación gestionada.
- No modificar precios, planes base ni productos.
- No crear ofertas de prueba gratuita.
- No modificar capturas promocionales, icono ni metadatos.
- No modificar el límite diario Free.
- No subir APK o AAB.
- No publicar nuevas versiones.
- No instalar Firebase u otras dependencias de analítica todavía.
- No crear un backend.
- No eliminar cambios locales preexistentes.
- No exponer credenciales.

## 8. Entregable

Implementa las correcciones y genera:

`docs/repbuzz-android-monetization-fix.md`

Incluye:

- Estado inicial del repositorio.
- Cambios preexistentes conservados e integrados.
- Problemas corregidos.
- Archivos modificados.
- Pruebas ejecutadas y resultados.
- Capturas de diagnóstico del paywall.
- Diferencias entre pruebas locales y pruebas reales de Google Play.
- Riesgos residuales.
- Acciones manuales pendientes.
- Commits locales.

No declares la actualización lista para producción si todavía existen escenarios críticos de compra sin verificar.

L2. Original `feat/play-store-aso` at `c98a05f` contained unrelated Android version, notification, formatting, localization and design changes; Billing repo had +146/−49 lines and an untracked verified Robolectric suite. Also untracked: registry files, formatting and notification tests, audit and diagnostic PNG. No staged files. Independent sibling worktree created from `develop` without touching the old checkout. GET `applications.tracks.releases.list` returned production `RELEASE_LIFECYCLE_STATE_PUBLISHED`, `4 (1.3)`, active versionCode 4; internal returned active versionCode 3 despite label `2 (1.1)`. This does not establish exact source SHA of production. No Play edit opened.
L3. RED: the retained `BillingPremiumStateRepositoryTest` fails to compile against clean baseline (missing injection seam). Baseline also has incompatible `DesignScreensRoborazziTest` and `PaywallCopyMatrixContractTest` references. Brought across the existing test-only compatibility updates for those two fixtures; no baseline images or unrelated app code. Imported the acknowledgment repository byte-for-byte; isolated GREEN rerun pending.
L4. GREEN: `:app:testDebugUnitTest --offline --no-daemon --tests '*BillingPremiumStateRepositoryTest'` passed after both pre-existing compatibility updates: 29 passed, no skips/errors/failures. No production or real checkout proof.
L5. Independent T1 verification withheld sign-off: held ownership callbacks could block a paid callback and catalog; deferred tokens could stay stuck after rediscovery; cache I/O failure could stop `ITEM_NOT_OWNED` retry. T2 releases the snapshot lock before SDK query and guards application by revision, loads catalog independently, records in-memory ownership before best-effort persistence, and rechecks/re-enables eligible tokens. All four proposed probes added.
L6. Policy RED: missing offer policy; dedicated policy GREEN (5 tests). Repository RED: reconciliation and timeout APIs missing. First focused integration run GREEN, 45 tests (36 Billing, 5 policy, 2 copy-matrix, 2 localization). Additional catalog, cancellation, stale terms, pending and expiry tests and diagnostic fixtures were added for the full check.
L7. `b520d1d` includes the paywall/Billing correction, 15 localizations, tests and report. This coherent slice exceeds the advisory line forecast because it carries all locales and behavioral regressions together. `:app:testDebugUnitTest --offline --no-daemon` on isolated final source: 73 passed across eight suites, 0 failed or skipped; render pass immediately before the final code-only pending race probe: 72 passed and produced both diagnostic fixtures. No licensed Play verification or Google Play mutation.
L8. Scoped independent recheck confirmed all four original acknowledgment and reconciliation probes passed. Native review `review-72ee0cb79407a63e` ran four lenses; refuter closure was `escalated` (`unknown_causality` for one duplicate checkout report). Two unique grounded concerns remain in the independent lane: an immediate `ITEM_ALREADY_OWNED` rejection incorrectly retained an unresolved checkout marker, and expiry enforced the cache deadline without giving reachable Play a chance to confirm current ownership. No approval or acknowledgment receipt was issued.
L9. RED against `b520d1d`: both added checkout-rejection and expired-ownership tests failed. `32c9813` clears the waiter for immediate rejected launches and rechecks Play before expiry can remove a previously verified entitlement. GREEN: `:app:testDebugUnitTest --offline --no-daemon` passed 75 tests across 8 suites, including 44 Billing, with no failures or skips. This is local proof only.
L10. Scoped independent recheck verified the two L9 fixes and direct timeout/offline behaviors. The verifier did not run a continuously collected wall-clock timer or licensed Play checkout.
L11. On `32c9813`, native review `review-ca5be2e235554d80` mapped five corroborated findings and accepted one 200-line correction plan: pending/checkout ordering, nonmodal cancellation, Japanese intro phase wording, missing acknowledgment callback, and failed-query precedence. The three Billing probes reproduced actual failures on `32c9813`. Updated code and all five regression probes are in the bounded batch; isolated full suite pending.
L12. First bounded GREEN attempt: 79/80. The failing pre-existing test intentionally held an acknowledgment for 31 seconds to enforce unlimited waiting; that conflicted with the new 12-second missing-callback policy. Retained the concurrent no-overlap assertion during the outstanding request and the post-success deduplication assertion; the new timeout test verifies recovery from an expired wait. Fixed the fake's callback registration order so the harness signals only after registration. Rerun launched.
L13. Final bounded rerun: `:app:testDebugUnitTest --offline --no-daemon`, 80 passed in eight suites, including 47 Billing; zero failures, errors or skips. Commit `deb27fc` changed 139 authored lines within the 200-line native correction. The frozen targeted validator confirmed all five original findings corrected and reported one introduced regression: an older successful empty ownership query can revoke verified Pro while a newer query is still in flight. Native closure: `escalated` (`targeted_validator_rejected`), no approval or receipt. No second correction allowed for a new finding in this transaction. Next separate change: pin both stale-negative ordering and newer-failed/older-positive ordering; then perform licensed Play Billing Lab validation. Neither the app nor review ASO was published or changed remotely.
