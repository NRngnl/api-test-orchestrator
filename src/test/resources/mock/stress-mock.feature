Feature: stress mock

Scenario: pathMatches('/slow')
* def responseDelay = 400
* def response = { ok: true }

Scenario: pathMatches('/health')
* def response = { ok: true }
