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

import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;

/** The display and action options of a view, as the sources and the page script need them. */
@ExportedBean(defaultVisibility = 100)
public record ViewSettings(@Exported int noOfPipelines, @Exported int noOfColumns, @Exported int updateInterval,
                           @Exported boolean pagingEnabled, @Exported boolean showAggregatedPipeline,
                           @Exported boolean showChanges, @Exported boolean showDescription,
                           @Exported boolean showTotalBuildTime, @Exported boolean showTestResults,
                           @Exported boolean showStaticAnalysisResults, @Exported boolean showPromotions,
                           @Exported boolean showAbsoluteDateTime, @Exported boolean allowPipelineStart,
                           @Exported boolean allowManualTriggers, @Exported boolean allowRebuild,
                           @Exported boolean allowAbort,
                           @Exported boolean showSubPipelines, @Exported boolean showParameters) {

    /** Settings that do not show the parameters a pipeline ran with. */
    public ViewSettings(int noOfPipelines, int noOfColumns, int updateInterval, boolean pagingEnabled,
                        boolean showAggregatedPipeline, boolean showChanges, boolean showDescription,
                        boolean showTotalBuildTime, boolean showTestResults, boolean showStaticAnalysisResults,
                        boolean showPromotions, boolean showAbsoluteDateTime, boolean allowPipelineStart,
                        boolean allowManualTriggers, boolean allowRebuild, boolean allowAbort, boolean showSubPipelines) {
        this(noOfPipelines, noOfColumns, updateInterval, pagingEnabled, showAggregatedPipeline, showChanges,
                showDescription, showTotalBuildTime, showTestResults, showStaticAnalysisResults, showPromotions,
                showAbsoluteDateTime, allowPipelineStart, allowManualTriggers, allowRebuild, allowAbort,
                showSubPipelines, false);
    }

    /** The same settings with stages opened into sub-pipelines or not. */
    public ViewSettings withSubPipelines(boolean show) {
        return new ViewSettings(noOfPipelines, noOfColumns, updateInterval, pagingEnabled, showAggregatedPipeline,
                showChanges, showDescription, showTotalBuildTime, showTestResults, showStaticAnalysisResults,
                showPromotions, showAbsoluteDateTime, allowPipelineStart, allowManualTriggers, allowRebuild, allowAbort,
                show, showParameters);
    }
}
