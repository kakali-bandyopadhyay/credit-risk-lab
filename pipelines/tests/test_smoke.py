from importlib import import_module


def test_pipeline_scaffold_modules_import():
    for module in (
        "pipelines.fetch_fred",
        "pipelines.gen_synthetic",
        "pipelines.load_pg",
        "pipelines.crosscheck_kupiec",
    ):
        assert import_module(module) is not None
