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
 * A field of the form a manual step on a parameterized job opens before it starts the build.
 *
 * @param name the parameter's name
 * @param type how the field is edited: {@code string}, {@code text}, {@code boolean}, {@code choice},
 *             {@code password} (never prefilled: left empty, the build gets the upstream build's value or the
 *             default) or {@code fixed} (a kind of parameter the form cannot edit, passed on as without the form)
 * @param value the prefilled value: the upstream build's where it has the parameter, else the job's default
 * @param choices the values a {@code choice} field offers; empty for the other types
 * @param description the parameter's description as plain text
 */
@ExportedBean(defaultVisibility = 100)
public record ParameterField(@Exported String name, @Exported String type, @Exported String value,
                             @Exported List<String> choices, @Exported String description) {

    public ParameterField {
        choices = choices == null ? List.of() : List.copyOf(choices);
    }
}
