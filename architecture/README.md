# Adapters architecture

This module holds one test, `ModuleRelationsTest`, and no code: each module with main code uses only its own Porelo packages and those of the Porelo modules its pom declares directly, test and provided scope left out, and a class reaching any other package below `org.fuin.porelo` fails the build and is named.
The rule reads every compiled main class of a module, whatever its package, so a use through a library's bytecode is seen too; every package outside `org.fuin.porelo` is free.
The test also holds its list of allowed modules equal to the Porelo dependencies each pom, its profiles and its parents declare outside test and provided scope, and every directory with `src/main/java` to the list, so neither a pom nor a new module can drift from it, and a planted test class keeps the rule seen red. The shared skill porelo-code's section on package relations says how the rule is shaped. Nothing here is published.
