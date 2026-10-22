# XML Wiring Layout

## Main entry

`product/idea-plugin/src/main/resources/META-INF/plugin.xml` includes the descriptor aggregator from each Gradle module. The root plugin project composes those module resources into the classic plugin JAR, so the `xi:include` resources share the plugin class loader.

## Wiring domains

- `org.cangnova.cangjie.domain.*.xml`: domain module aggregators
- `org.cangnova.cangjie.ide.*.xml`: IDE module aggregators
- `META-INF/*.xml`: individual extension and service registration groups owned by each module

## Rule

Each registration file should describe one responsibility domain. A module aggregator may include its registrations, while the main plugin descriptor only declares plugin identity dependencies and includes module aggregators.
No historical “catch-all” implementation registration should remain.
