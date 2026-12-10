Feature: an order creates an invoice in billing

Background:
* def orders = ato.apps().url('orders')
* def billing = ato.apps().url('billing')
* ato.mocks().start({ feature: 'classpath:payment-provider.feature', port: 9090 })
* configure afterScenario = function() { ato.mocks().stopAll() }

Scenario: a new order is invoiced and stored in both databases
Given url orders
And path 'orders'
And param item = 'notebook'
And param amount = 25
When method post
Then status 201
* match response == { id: '#number', status: 'PAID' }
* def orderId = response.id

Given url billing
And path 'invoices'
And param orderId = orderId
When method get
Then status 200
* match response == { id: '#number', orderId: '#(orderId)', amount: 25, paymentStatus: 'approved', paymentRef: '#("charge-" + orderId)' }

* def orderRows = ato.db('orders').query('select item, amount, status from purchase_orders where id = ?', [orderId])
* match orderRows == [{ item: 'notebook', amount: 25, status: 'PAID' }]
* def invoiceRows = ato.db('billing').query('select order_id, amount, payment_status from invoices where order_id = ?', [orderId])
* match invoiceRows == [{ order_id: '#(orderId)', amount: 25, payment_status: 'approved' }]
