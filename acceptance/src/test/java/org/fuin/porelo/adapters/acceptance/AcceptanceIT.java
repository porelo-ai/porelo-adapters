package org.fuin.porelo.adapters.acceptance;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeEngines;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Runs the live-forge feature files: a task's runs at a real pull request on GitHub and on Forgejo.
 *
 * <p>Steps come from the kit and from this module; the scenarios are selected by their tags alone,
 * since each needs a test identity and none runs by default.
 */
@Suite
@IncludeEngines("cucumber")
@SelectClasspathResource("org/fuin/porelo/adapters/acceptance")
@ConfigurationParameter(
        key = "cucumber.glue",
        value = "org.fuin.porelo.acceptance,org.fuin.porelo.adapters.acceptance")
public class AcceptanceIT {}
