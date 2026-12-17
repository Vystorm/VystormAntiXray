package at.esoren.vystormantixray.hooks;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.survey.ChunkSurvey;
import Vystorm.vystorm_core.survey.SurveyListener;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;

/**
 * The one place that implements a Core survey type. Kept out of {@code FullMode}: the JVM verifier loads
 * {@link SurveyListener} when it checks the main class, so with a Core older than the survey the plugin would fail to
 * load with a stack trace instead of saying in one line which Core it needs. This class is loaded only after the gate.
 * Server thread. Internal, not API.
 */
public final class SurveyHook {
    private SurveyHook() {}

    /** Every new, loaded or changed survey record goes to {@code record}; closing the result stops it. */
    public static AutoCloseable listen(API core, Plugin plugin, Consumer<ChunkSurvey> record) {
        return core.survey().listen(plugin, new SurveyListener() {
            @Override public void loaded(UUID worldId, int cx, int cz, ChunkSurvey s) { if (s != null) record.accept(s); }
            @Override public void surveyed(ChunkSurvey s) { record.accept(s); }
            @Override public void changed(ChunkSurvey before, ChunkSurvey after) { record.accept(after); }
        }, true);
    }
}
