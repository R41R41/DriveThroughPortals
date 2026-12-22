stonecutter active "1.21.11"

// See https://stonecutter.kikugie.dev/wiki/config/params
stonecutter parameters {
    swaps["minecraft"] = "\"${current.version}\";"

    // Source files are kept in the 1.21.11 (Mojang names) form; these rewrite them for newer versions.
    replacements {
        string(current.parsed >= "26.1") {
            replace("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents", "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents")
            replace("ItemGroupEvents.modifyEntriesEvent", "CreativeModeTabEvents.modifyOutputEvent")
            replace("ServerTickEvents.END_WORLD_TICK", "ServerTickEvents.END_LEVEL_TICK")
            replace("HolderLookup", "HolderGetter")
        }
    }
}
