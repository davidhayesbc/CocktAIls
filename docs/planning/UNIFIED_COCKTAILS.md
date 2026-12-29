# Catalogue-first CocktAIls UX

This plan supersedes the old separate Make/Recipes browsing model. All catalogue packs remain local read-only inputs; household bar records, photos, recipes and editable history keep their current IDs and database. No data migration or pack redistribution.

## Milestone 1: one recipe library
- Cocktails, My Bar and More are the only primary destinations. With a recipe catalogue installed, the default is Make now. All, Missing one and Favorites use the same result set and search by drink or ingredient.
- One card per known family, best available formulation first. Household recipes keep distinct source/formulation IDs; explicitly link an existing personal family to a catalogue family from the personal recipe's actions. Never merge by name.
- Resolve canonical ingredients through the catalogue's exact names, aliases and validated barcode/size matches. A custom household ingredient with no catalogue ID uses its exact local ingredient ID. Out-of-stock entries and other homes never count. Known excluded/invalid/size-conflicting products do not count. Only catalogue-authored equivalent, preparation or substitution rules count; show the match basis. Optional lines do not block a recipe. Stock assumes sufficient quantity.
- Details retain provenance, methods, alternate versions and tasting notes. Catalogue notes, favorites and history are personal overlays keyed by stable source IDs; never delete on pack refresh. Scale numeric quantities only with a known single yield, leaving top-up or as-written quantities unchanged.
- Household backup has an optional `cataloguePersonal` extension containing only personal overlays, not recipe pack content or keys. Validate before import; duplicate note IDs merge, existing favorites and links win on conflict.

## Milestone 2: faster intake and bar
- First camera use shows existing explanation and permission prompt. Subsequent Add bottles launches scanning immediately except an unfinished review or label capture, which resumes safely.
- Exact local matches use compact photo/name/brand/category/package verification, Add & scan next, optional Edit/photo/discard. Reference images are exact-barcode display-only and never become personal photos. Each accepted draft is idempotent; existing product warnings distinguish intentional additional stock.
- Unknown barcodes can search the installed bottle catalogue by name. Explicit selection copies metadata, not the candidate barcode or photo; it is not verified barcode evidence. Otherwise capture a label or use existing manual/consented lookup routes. Review remains the durable exception queue.
- My Bar supports search, category and low/out filters, pantry shortcut, and explicit recipe-ingredient mapping on bottle detail; catalogue mapping belongs to the home and exact bottle identity.

## Milestone 3: shopping and settings
- Shopping uses the same availability engine, showing restock and distinct newly makeable families with example cocktails. Re-evaluate proposed additions; never count an already-ready family or variants as multiple cocktails.
- More groups homes/people, catalogue updates, backup/sharing, and advanced lookup/diagnostics. Existing provider credentials/permissions and detailed capture controls remain accessible, not enabled by default.

## Acceptance
Run shared-core tests, Android compile/lint and emulator instrumentation. Regression fixture covers explicit family links, unrelated same-name recipes, distinct 375/750 mL products, location/Out/conflicting size consistency, shopping deduplication, overlay roundtrip and missing catalogue fallback. Rehearse upgrade from signed Preview 42 using a disposable emulator with synthetic household data, and inspect actual screens before release. If an environment cannot execute a gate, explicitly record the gap; no claim of a passed build until CI reports success.
