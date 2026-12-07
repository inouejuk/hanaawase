Maven copies this marker to build/tmp/junit before forking the test JVM.
This makes java.io.tmpdir available on the first build without an extra plugin dependency.
Tomcat, Mockito and SQLite JDBC test temporary files use this generated directory.
This file is test infrastructure; it is not an application runtime setting.
