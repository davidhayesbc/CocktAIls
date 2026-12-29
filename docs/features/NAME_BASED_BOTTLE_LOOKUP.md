# Catalogue-first bottle intake and optional name lookup

The barcode scanner checks the household and installed offline products only. An exact match still offers the compact verification and add-next flow. A miss is a local draft, not a network or AI job. Find bottle by name opens the local catalogue; if it has no suitable match, explicitly tap **Search web by name** using brand, product name, volume, and optionally the market. Name search never replaces the scanned UPC/EAN with a result's UPC/EAN.

Select a specific result to fetch the product page. The configured text extractor (Ollama Cloud first, otherwise on-device Qwen) proposes only supported, quoted facts. Review the source and select details to use. Existing values, particularly size and ABV, are not preselected for replacement. Canadian Dubonnet Rouge 750 mL can have 14.8% ABV while the U.S. product with the same name and volume has 19%; 375 mL and 750 mL Cointreau are different variants. Neither name nor manufacturer is proof of barcode identity. No automatic merging across results.

If the page provides an HTTPS product image, optionally confirm permission, preview the image, and explicitly choose it. A web image never replaces an existing label photo. The downloader uses public-only checked DNS, no redirects or credentials, bounded bytes/time, and a metadata-stripped JPEG. Source attribution is preserved with a hash, and only selected facts matching the final accepted draft are exported as source evidence. If an image is missing, unavailable, wrong or not authorized for use, use a personal label photo instead. Do not redistribute downloaded photos in catalogue packs.

Previously queued automated work is retired without deleting the intake draft. Old reports and photos remain available. The legacy worker has no enabled network/AI plan, and no new automatic label OCR/AI or barcode web job is scheduled. Offline manual intake and review remain available. Provider credentials and existing household data are retained.

## Verification

Unit fixtures: name-only query; no automatic network on barcode miss; market and package variants; per-field selection; preservation of user label photo; source-bound image provenance; public-only image address policy. UI fixture checks typing is local, explicit web search, explicit source selection, and no automatic overwrite of 14.8% ABV with 19%.
