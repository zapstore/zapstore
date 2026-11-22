package dev.zapstore.app

/** A test that installs an app on the device. Excluded from the default instrumentation run; see `make test-install`. */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class InstallsApp
