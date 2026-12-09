function fn() {
  const Framework = Java.type("io.vtz.apitest.interfaces.facade.ApiTestOrchestrator");
  return { ato: Framework.fromEnvironment() };
}
