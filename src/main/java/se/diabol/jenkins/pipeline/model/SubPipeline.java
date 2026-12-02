/*
This file is part of Delivery Pipeline Plugin.

Delivery Pipeline Plugin is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

Delivery Pipeline Plugin is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with Delivery Pipeline Plugin.
If not, see <http://www.gnu.org/licenses/>.
*/
package se.diabol.jenkins.pipeline.model;

import java.util.List;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;

/**
 * What a stage opens into: the pipeline a {@code SubPipelineAction} on the stage's build names, or else the builds
 * the stage's builds started, one row each.
 *
 * @param build the stage's build, as its full display name ("Backup #12"), for the panel's title
 * @param url the stage's build's URL, relative to the root
 * @param pipeline the named pipeline instance, drawn as a component draws it; null for rows
 * @param rows the started builds, one task each; empty for a named pipeline
 * @param lanes the status of each lane, one dot each in the stage's box: a row of the named pipeline's grid, or a
 *              started build
 */
@ExportedBean(defaultVisibility = 100)
public record SubPipeline(@Exported String build, @Exported String url, @Exported Pipeline pipeline,
                          @Exported List<Task> rows, @Exported List<Status> lanes) {

    public SubPipeline {
        rows = List.copyOf(rows);
        lanes = List.copyOf(lanes);
    }

    /** Where the sub-pipeline comes from: "action" for a named pipeline, "started" for rows. */
    @Exported
    public String source() {
        return pipeline != null ? "action" : "started";
    }
}
