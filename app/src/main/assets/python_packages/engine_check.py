"""After an engine is installed (EngineUpdater.update): imports it through Comfort's wrapper,
the way downloads use it. Prints ENGINE_OK, or ENGINE_FAILED and the error's last line and exits 1,
so a fork or release that doesn't work with Comfort is taken out again."""
import importlib
import sys
import traceback

try:
    importlib.import_module(sys.argv[1])
    print("ENGINE_OK", flush=True)
except BaseException:  # noqa: BLE001 - anything that stops it loading
    last = traceback.format_exc().strip().splitlines()[-1]
    print("ENGINE_FAILED " + last, flush=True)
    sys.exit(1)
