package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderStudioScript

internal object ReaderStudioFoliate {
    fun installScript(prefs: ReaderPreferences): String = """(function() {
  var wide = ${ReaderWideContentFit.SCRIPT};
  var studio = { apply: ${ReaderStudioScript.APPLY_TO_DOCUMENT} };
  studio.fit = function(doc) {
    if (doc && studio.cfg && doc.__enveStudioSig !== studio.sig) {
      try {
        studio.apply(doc, studio.cfg);
        doc.__enveStudioSig = studio.sig;
      } catch (error) {
        console.warn('Reader Studio failed', error);
      }
    }
    return wide(doc);
  };
  window.enveStudio = studio;
})();
""" + updateScript(prefs)

    fun updateScript(prefs: ReaderPreferences): String = """(function() {
  var studio = window.enveStudio;
  if (!studio || !window.enveReader) return;
  studio.cfg = ${ReaderStudioScript.configurationJson(prefs)};
  studio.sig = JSON.stringify(studio.cfg);
  window.enveReader.installWideContentFit(studio.fit);
})();"""
}
