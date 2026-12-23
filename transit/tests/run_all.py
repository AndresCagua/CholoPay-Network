import importlib
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

modules = [
    importlib.import_module('test_transit'),
    importlib.import_module('p16_invalid_recovery'),
    importlib.import_module('p16_observability_contract'),
    importlib.import_module('p16_persistence_contract'),
    importlib.import_module('p16_replay_contract'),
    importlib.import_module('p16_transit_health'),
]
suite = unittest.TestSuite()
for module in modules:
    suite.addTests(unittest.defaultTestLoader.loadTestsFromModule(module))
if not unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful():
    raise SystemExit(1)
