package org.example.mineur;

import org.bukkit.block.Block;
import org.bukkit.plugin.java.JavaPlugin;
import org.example.MinePlugin;
import org.example.progression.GlobalProgressionManager;

import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Marque temporairement les événements déclenchés par le mineur automatisé.
 *
 * <p>Le contexte est local au thread principal et toujours nettoyé dans un
 * {@code finally}. Les modules internes peuvent ainsi éviter de comptabiliser
 * la casse automatisée comme une action manuelle du joueur.</p>
 */
public final class AutomatedMiningContext {

    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private AutomatedMiningContext() {
        // Classe utilitaire.
    }

    public static boolean isActive() {
        return DEPTH.get() > 0;
    }

    /** Met à jour la provenance seulement après la validation de la mutation. */
    public static void synchronizeCommittedBlock(JavaPlugin plugin, Block block, boolean artificial) {
        if (plugin instanceof MinePlugin minePlugin) {
            GlobalProgressionManager progression = minePlugin.getGlobalProgressionManager();
            if (progression != null) {
                try {
                    progression.synchronizeArtificialBlock(block, artificial);
                } catch (RuntimeException exception) {
                    plugin.getLogger().log(Level.WARNING,
                            "Le bloc a été modifié, mais sa provenance n'a pas pu être enregistrée.",
                            exception);
                }
            }
        }
    }

    public static <T> T call(Supplier<T> action) {
        int previous = DEPTH.get();
        DEPTH.set(previous + 1);
        try {
            return action.get();
        } finally {
            if (previous == 0) {
                DEPTH.remove();
            } else {
                DEPTH.set(previous);
            }
        }
    }
}
