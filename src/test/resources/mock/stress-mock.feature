Feature: stress mock

Scenario: pathMatches('/slow')
* slowArrived.countDown()
* def responseDelay = 60000
* def response = { ok: true }

Scenario: pathMatches('/health')
* def response = { ok: true }
