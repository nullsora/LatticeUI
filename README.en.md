# LatticeUI

[简体中文](README.md) · English · [Official guide](https://latticeui.nullsora.com/en/guide/)

Arrange your Minecraft inventory, equipment, and crafting grid in separate windows. Keep armor on the left, crafting on the right, and open a shulker box alongside them to move items between windows.

LatticeUI saves two layouts: one for your survival inventory and a **shared overlay** for screens such as chests, furnaces, and crafting tables. These screens keep their own player slots and Shift-click behavior.

## Installation

The [0.1.0-beta.1 public prerelease](https://github.com/nullsora/LatticeUI/releases/tag/v0.1.0-beta.1) targets **Minecraft 1.21.1 · NeoForge 21.1.264 or later · Java 21**.

Place both files in your instance's `mods/` directory. For multiplayer, install the same versions on the server.

- Kotlin for Forge: `kotlinforforge-5.12.0-all.jar`
- LatticeUI: `latticeui-0.1.0-beta.1.jar`

The base mod works on its own. For JEI, Curios, Sophisticated Backpacks, or Beyond Dimensions, install [LatticeUI Compat](https://latticeui.nullsora.com/en/guide/compat) and the matching mods and dependencies listed there. Curios `9.6.0` and `9.6.1` require NeoForge `21.1.265` or later.

Back up your worlds and `config/latticeui/` before upgrading. Layout formats and extension APIs may change during development. Use matching builds of LatticeUI and LatticeUI Compat.

## Arrange your inventory

Open your survival inventory (`E` by default). Windows can sit side by side or overlap completely. Click a window to bring it to the front of its layer. You can use the exposed part of a slot, but you can't click through blank or transparent areas of a window.

| Action | How |
| --- | --- |
| Add a module | Click the gear in the bottom right, then **Add module...** |
| Move a window | Drag its title bar to snap to the 9-pixel GUI grid. Release to place it or press `Esc` to cancel. |
| Keep a window on top | Click the title bar pin. Even the active window stays behind pinned windows unless you pin it too. |
| Change the layout | With an empty cursor, right-click the title bar to choose a size, variant, anchor, or title display mode, where supported. |
| Minimize and restore | Click `−`, then click the window's taskbar icon to bring it back. |
| Close a window or tab | With an empty cursor, click `×` on the title bar to close the whole window and clear its pin, or on a tab to close just that tab. |

With hover titles enabled, move the pointer into a window to reveal its controls. The title opens above the window when there's room, or below it otherwise. If two windows share the same top edge and the front window covers only part of the back one, the back title can still open in full. Decorative trim over a button won't block clicks.

Open a chest and use the gear again to customize the shared overlay. New windows use remembered positions first. Otherwise, LatticeUI tries to avoid the original container, recipe book, and other windows. You can drag windows over the original screen.

Use **Gear → Import / Export layout** to share the current layout through `config/latticeui/exports/`. Regular modules include their initial stacking order and pins. Personal minimized states, taskbar order, carried container restore records, and interface colors stay local. Importing replaces the current layout, so export a backup first.

## Carried containers

Keep a shulker box or ender chest in your main inventory or hotbar. Hover over it and press `V` (**Open carried container** in Controls). Each shulker box has its own contents. An ender chest opens your personal ender inventory.

- **Group or split tabs.** With an empty cursor, drag one tab onto the exposed tab bar of a compatible window, or drop it in empty space to split it off. Dragging the group handle only moves the window. Pick up an item, switch tabs, and place it on the other page. Shift-click a carried slot to move its contents back to your inventory.
- **Choose ingredient sources.** By default, the selected tab of each expanded group participates in double-click collection and ingredient supply, even when fully covered. Client settings let you opt background tabs into each action separately. Minimizing or temporarily hiding a group keeps valid access but excludes every tab from collection, filling, and refilling. Minimizing equipment doesn't disable Shift-click auto-equip.
- **Reopen a container.** Moving or replacing the source item ends access to that tab. If the source is still valid, pressing `V` over it restores a minimized group and selects the tab.

Server admins can control shulker box and ender chest access independently with `carriedShulkerAccess` and `carriedEnderAccess` in `config/latticeui-server.toml`. Both default to `true`.

## Taskbar and window placement

Every expanded or minimized window has an icon. A tab group shares one icon. Drag icons to reorder them without changing the stacking order. Scroll or use the arrows to browse a crowded taskbar.

- **Left-click** a short underline to activate a background window, a highlighted icon with a long underline to minimize the active window, or an icon without a line to restore and activate it. Windows return to their original positions when possible, even if another window is there.
- **Right-click** an icon to pin, unpin, minimize, restore, or close the window. Can't reach its title bar? Choose **Move to…** and left-click a new position. Press `Esc` or right-click to cancel.
- **Click the narrow strip to the right of the gear** to temporarily hide all expanded windows, including pinned ones. This reveals the original container or the game world behind your inventory. Click again to bring them back in order, or click an icon to bring them back and activate that window. Other minimized windows stay minimized.

You can move, switch, minimize, and restore windows while holding an item. Finish splitting stacks or wait for pending inventory actions first. Closing the screen saves stacking order, pins, minimized states, and taskbar order, but not temporary hiding.

With **Auto-hide taskbar** enabled, pause the pointer at the bottom edge to reveal the bar. LatticeUI also temporarily hides the bar if it would overlap a container or recipe book.

**Missing a window from the taskbar?** After a resize, windows that fit move back on screen without losing their saved positions. Only windows larger than the available area collapse and lose their icons. Reduce GUI Scale or enlarge the game window, then reopen any affected carried containers.

## Screen and module settings

- **Disable the overlay:** Choose **Gear → Disable overlay for this screen**. This affects the same screen type in the current world or server. Re-enable it from the top-left gear to get your layout back without restoring old container access.
- **Interface colors:** Choose **Gear → Interface colors** to preview presets or edit five base colors and their opacity. Confirm to save, save an edited preset as a custom palette, or press `Esc` to discard the preview. Colors apply across worlds and servers without changing module skins, items, or native screens. Import and export individual palettes as JSON in `config/latticeui/palettes/`.
- **Defaults for new modules:** Open **Mods → LatticeUI → Config → Client Settings → Module defaults**. Changes to `config/latticeui/module-defaults.json` take effect after a restart and leave existing layouts intact.
- **Custom skins:** Resource packs can override skin definitions in `assets/<namespace>/latticeui/module_skins/*.json`.

## Development

Start with the [public API](src/main/kotlin/com/nullsora/latticeui/api/). Register your module definition with [ModuleRegistries](src/main/kotlin/com/nullsora/latticeui/api/ModuleRegistry.kt) during common initialization, then register a factory with [ClientModules](src/main/kotlin/com/nullsora/latticeui/api/client/ClientModules.kt) on the client. Use the [server API](src/main/kotlin/com/nullsora/latticeui/api/server/) to validate inventory operations.

Use JDK 21 and run the Gradle Wrapper from the repository root. In PowerShell, replace `sh ./gradlew` with `.\gradlew.bat`.

```sh
sh ./gradlew build       # Create build/libs/latticeui-0.1.0-beta.1.jar
sh ./gradlew runClient   # Launch the development client
sh ./gradlew quickCheck  # Run JUnit and verify the results
sh ./gradlew fullCheck   # Also run server GameTests and check the release JAR
```

`fullCheck` starts a Minecraft server. Read the [Minecraft EULA](https://aka.ms/MinecraftEULA) first. If you agree, set `eula=true` in `run/gameTestServer/eula.txt`.

## License

[MIT](LICENSE). See also the [NeoForged template license](TEMPLATE_LICENSE.txt) and the [Mojang mappings license](https://github.com/NeoForged/NeoForm/blob/main/Mojang.md).
