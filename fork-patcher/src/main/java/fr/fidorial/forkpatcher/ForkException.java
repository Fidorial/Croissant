package fr.fidorial.forkpatcher;

import org.gradle.api.GradleException;

/// Something the user has to know or to do. The message is shown as is by Gradle.
public final class ForkException extends GradleException {

    ForkException(final String message) {
        super(message);
    }

    ForkException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
