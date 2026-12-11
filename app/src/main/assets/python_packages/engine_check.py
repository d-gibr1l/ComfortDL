"""Before a new engine version replaces the installed one (EngineUpdater.update): imports it
through Comfort's wrapper, the way downloads use it, from its staging folder (argv[2]). Prints
ENGINE_OK, or ENGINE_FAILED and the error's last line and exits 1, so a fork or release that
doesn't work with Comfort never goes in."""
import importlib
import sys
import traceback

# A new version still in its staging folder is checked from there, before it replaces the
# installed one: that folder goes first on the path, so its package is the one imported.
if len(sys.argv) > 2 and sys.argv[2]:
    sys.path.insert(0, sys.argv[2])

try:
    importlib.import_module(sys.argv[1])
    print("ENGINE_OK", flush=True)
except BaseException:  # noqa: BLE001 - anything that stops it loading
    last = traceback.format_exc().strip().splitlines()[-1]
    print("ENGINE_FAILED " + last, flush=True)
    sys.exit(1)
