# R8 rules for the :ime app.
#
# Most keeps are handled elsewhere:
#   • The InputMethodService (ThaanaInputMethodService) + SettingsActivity are referenced from the manifest,
#     so AGP keeps them automatically.
#   • The JNI bridge keeps (native methods + TkResponse constructed by name) ship with :engine's
#     consumer-rules.pro, applied here during shrinking.
#   • Compose / AndroidX libraries provide their own consumer rules.
#
# Nothing app-specific relies on reflection, so no extra keeps are needed here. Add any below if that
# changes (e.g. a class instantiated purely by name/reflection).
