package com.example.qqaihelper.tools

import java.io.IOException

/** No eligible normal tool is registered for this format. Never falls back to another script. */
class DocumentToolUnavailableException(val extension: String) :
    IOException("No available document tool for .$extension")
