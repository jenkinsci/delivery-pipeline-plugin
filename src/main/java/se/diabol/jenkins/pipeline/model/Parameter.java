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

import hudson.model.FileParameterValue;
import hudson.model.ParameterValue;
import hudson.model.ParametersAction;
import hudson.model.Run;
import java.util.ArrayList;
import java.util.List;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;

/**
 * A parameter a pipeline ran with: its name and value as the view shows them.
 *
 * @param name the parameter's name
 * @param value its value as text; {@link #MASK} for a sensitive one, such as a password, whose value never leaves
 *              the controller
 * @param sensitive whether the value is masked
 */
@ExportedBean(defaultVisibility = 100)
public record Parameter(@Exported String name, @Exported String value, @Exported boolean sensitive) {

    /** What the view shows for the value of a sensitive parameter. */
    public static final String MASK = "********";

    /** The parameters of a build, in the order the build has them; none when it has none. */
    public static List<Parameter> of(Run<?, ?> run) {
        ParametersAction action = run == null ? null : run.getAction(ParametersAction.class);
        if (action == null) {
            return List.of();
        }
        List<Parameter> result = new ArrayList<>();
        for (ParameterValue value : action.getParameters()) {
            result.add(of(value));
        }
        return result;
    }

    /** One parameter value, masked when it is sensitive. */
    public static Parameter of(ParameterValue value) {
        if (value.isSensitive()) {
            return new Parameter(value.getName(), MASK, true);
        }
        Object raw = value instanceof FileParameterValue file ? file.getOriginalFileName() : value.getValue();
        return new Parameter(value.getName(), raw == null ? "" : String.valueOf(raw), false);
    }
}
