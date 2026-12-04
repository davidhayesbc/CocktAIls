# Android UX review: revised flows

These two boards replace the first Make-only concept as the current Android design reference. All sample data and label illustrations are synthetic.

| Board | Screens |
|---|---|
| [Inventory and capture](inventory-and-capture.svg) | My Bar, bottle details, home picker, add options, barcode scan, manual entry, Review, draft details, label crop during Scan / Review |
| [Make, recipes and settings](recipes-and-settings.svg) | Make, At the shop, recipe catalogue, family/versions, recipe detail, tasting note, recipe editor, More, diagnostics |

## Interaction rules

- **My Bar:** The bottle row opens its exact inventory entry. The stock control is a separate target and never navigates. Show the user's exact-product label first, then an installed catalogue image matched by exact barcode, otherwise a generic placeholder. Never borrow a different product's label. Preserve the scroll position and active home on return.
- **Bottle details:** Zoom the existing label, add or retake without a barcode scan, and edit identity and specifications here. Show the source for an installed catalogue image used as a fallback; it is not copied into the household. Metadata lookup is opt-in and an attributed suggestion; applying a brand-only suggestion is valid. A photo change must not change stock, barcode, product identity, or a different product’s photo. Two homes can share the exact same product label; each keeps its own stock. The crop panel in the board is for Scan / Review. Replacing a saved label in My Bar previews it before you choose Save label or Cancel.
- **Capture and Review:** A permission denial or no camera match must leave manual entry usable. Keep the optional recipe ingredient explicitly distinct from the bottle name. A scan can be followed by another scan while lookup runs when available; pausing must remain visible and reversible. Put reprocessing and deletion behind secondary controls. Confirm deletion of only the draft, not a bottle already in My Bar.
- **Make / Recipes / Shop:** Ready and Missing one are distinct. Recipe cards and unlocked-drink examples navigate to their actual recipes; preserve the originating screen and search state on Back. Shop is tied to the target home, not phone GPS. Separate Low and Out from Half.
- **Recipe detail:** Servings, ingredients, method and Made it precede source and other technical details. Keep method/ingredient editing structured and ratings readable without icons or colour. Save notes explicitly.
- **More:** Keep household membership, catalogues/providers, import/export and diagnostics in separate groups. Keep advanced detail out of primary tasks. Preserve the opt-in and redaction boundaries of existing diagnostics. Exit remains reachable from More.
- **Accessibility:** 48 dp minimum for independent actions, wrapping and vertical scrolling on compact phones and at 200% font scale, and meaningful localized accessibility labels. Clear heading and proper Back behavior on detail screens. Check contrast in both themes; dark is pictured, not mandated.

The layouts communicate hierarchy, not fixed heights. In the app, scrolling, platform font size, keyboard and system insets take precedence over the mock geometry. Progress and empty states must describe actual data rather than imply setup, lookup, or sync succeeded.

## Phone review

1. Tap a saved bottle, zoom its label, and return to exactly where you were in My Bar. Change stock directly from the row and confirm it does not open details. For two products used as the same recipe ingredient, only the one with the photo should show it.
2. Add or retake a label from bottle details, without scanning. Cancel once and check the old label is still there. Then save a replacement and reopen the app offline to check that it stayed with the right product. Try a catalogue result that only fills Brand.
3. Deny camera permission and add manually. Then capture and review several bottles, pause/resume lookup, and delete one draft without affecting the others or any saved bottle.
4. Open a Ready card in Make, a Missing one card, and a result in Recipes. Compare versions, adjust servings, log a tasting note, and verify that Back restores the source list. In Shop, confirm which home you're shopping for.
5. On the smallest screen or largest text setting, scroll to the Make empty-state action. Check dark and light, then use TalkBack to reach stock, photo, navigation and rating controls.
