package com.fantamomo.git.rewriter.engine

// invalid command line; [message] is meant for the user
class ConfigParseException(message: String, cause: Throwable? = null) : Exception(message, cause)