package com.example.qqaihelper.tools

import java.io.IOException

/** More than one normal tool claims a document extension; user action is required to disambiguate. */
class AmbiguousDocumentToolException(val extension: String) :
    IOException("Multiple normal tools are registered for .$extension")
