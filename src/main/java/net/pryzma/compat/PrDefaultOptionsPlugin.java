package net.pryzma.compat;

import java.io.File;

import net.blay09.mods.defaultoptions.api.DefaultOptionsAPI;
import net.blay09.mods.defaultoptions.api.DefaultOptionsLoadStage;
import net.blay09.mods.defaultoptions.api.DefaultOptionsPlugin;
import net.pryzma.PryzmaConfig;

/**
 * Optional Default Options SPI integration for modpacks. Discovered via {@link java.util.ServiceLoader}
 * only when Default Options is installed; completely inert with zero classloading cost otherwise.
 */
public final class PrDefaultOptionsPlugin implements DefaultOptionsPlugin {
    // Default Options defaults to PRE_LOAD (Options.load()), which runs after @Mod("pryzma") has
    // already parsed optionspr.txt. Pinning EARLY_INIT restores the pack's defaults at the end of
    // GameConfig.<init> right before PryzmaConfig.load() touches the disk.
    @Override
    public void initialize() {
        DefaultOptionsAPI.registerOptionsFile(new File("optionspr.txt"))
                .withLoadStage(DefaultOptionsLoadStage.EARLY_INIT)
                .withSaveHandler(PryzmaConfig::save);
    }
}
