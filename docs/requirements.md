                        **1\. Problem Summary**

PayLink is a digital payment platform operating in Egypt that allows customers to settle their everyday utility bills through a mobile application or authorized shop agents. Instead of visiting service providers individually, customers can use their PayLink wallets to pay for electricity, water, mobile and internet services. The platform also generates revenue through transaction fees, while agents receive a commission for payments completed at their shops.

Since PayLink handles actual customer funds, the backend must guarantee that every transaction is processed correctly. A payment should never result in a duplicate charge, an incorrect wallet balance, or money being returned while the biller has already received the payment. To achieve this, the system needs a reliable payment process that can handle failures, support a high number of transactions, and accommodate changes in the external services it communicates with.

## Main Challenges and System Requirements

1\. Maintaining Accurate Financial Records

Every payment involves several operations, including checking account restrictions, reserving the required amount, communicating with the biller, and finalizing the transaction. A failure during any of these operations must not leave the customer's wallet in an inconsistent state. PayLink must therefore maintain an immutable ledger that records every financial movement, calculate balances from ledger entries, and use exact decimal values for monetary calculations. It must also prevent duplicate charges when requests are repeated and ensure that simultaneous payments cannot cause a wallet to have a negative balance.

2\. Handling Payments with Unconfirmed Results

A biller may receive a payment request but fail to respond within the allowed 10-second timeout. In this situation, PayLink cannot assume that the transaction failed, since the biller might have processed it successfully. The payment must be marked as Unknown, with the customer's funds remaining reserved. PayLink must then attempt to obtain the final result through scheduled status checks, asynchronous callbacks when supported, or reconciliation with the biller's settlement records. Funds can only be released after the system establishes that the payment was unsuccessful.

3\. Supporting Different Biller Communication Methods

PayLink communicates with several utility providers, each having its own technical requirements. ElectroCo uses REST APIs with JSON responses, AquaCo communicates through SOAP-style XML, TopUpNet provides asynchronous results through callbacks, and NetCo uses daily CSV files for batch processing. These differences should be handled independently within the biller integration module. This separation is also important for future changes, such as ElectroCo's API v2 update, which introduces new field names, piaster-based amounts, and request signing. Such changes should not require modifications to the wallet or payment-processing logic.

4\. Ensuring Reliability During High Demand

The platform must remain dependable during periods of heavy transaction activity and support a target throughput of 100 payments per second for one continuous minute. Problems affecting one external provider should not interrupt payments involving other available providers. Notification failures must also remain separate from payment processing, allowing transactions to complete even when an SMS or other notification service is unavailable. Business settings, including service fees and payment limits, should be configurable so they can be adjusted without requiring code changes.

5\. Providing Complete Traceability and Accountability

All financial operations and important administrative or support activities must leave a reliable record. These records should make it possible to identify who performed an action, when it happened, and why it was performed. PayLink must also compare its internal transaction records with the settlement files received from billers to identify differences and investigate unresolved payments. This information is essential for monitoring the platform, investigating customer complaints, and maintaining accurate financial records.

 

                                     **2.Stakeholders**

**External Stakeholders:**

1\. Customers

Individuals who use PayLink to pay their utility bills, including electricity, water, internet, and mobile services, through their digital wallets. They expect a smooth payment experience, accurate balance information, and clear details about service fees before confirming a transaction. They also rely on PayLink to protect their funds, prevent duplicate charges, and provide timely notifications about payment results.

2\. Agents

Local shop owners who provide PayLink services through dedicated terminals. They assist customers with cash deposits into their wallets and make bill payments on their behalf. Agents earn a commission equal to 40% of the service fee for every successfully completed agent-assisted payment. Therefore, they expect commissions and wallet transactions to be calculated and recorded accurately.

3\. Billers (Utility Companies)

External companies that provide utility services and receive payments through PayLink, including ElectroCo, AquaCo, TopUpNet, and NetCo. Each company communicates with PayLink through its own integration method, such as REST APIs, SOAP-based XML, asynchronous callbacks, or daily CSV files. They expect payment requests to be handled correctly and their settlement records to remain consistent with PayLink's records.

4\. Regulators

Governmental and financial authorities responsible for supervising services that handle customer funds. They are interested in ensuring that financial transactions are accurate, customer money is properly protected, and all activities can be traced through reliable records. PayLink must therefore maintain accurate ledgers and detailed audit logs to support transparency and compliance.

5\. External Notification Providers

Third-party services responsible for delivering messages through SMS, email, and push notification channels. These providers allow PayLink to inform customers about completed payments, failures, and other important updates. Since notification services may occasionally experience interruptions, PayLink must support retry mechanisms to handle delivery failures without affecting payment processing.

**Internal Stakeholders:**

6\. PayLink Management

The decision-makers responsible for the company's business objectives and overall performance. They focus on increasing revenue, maintaining customer trust, and ensuring that service fees and agent commissions are handled correctly. They also expect PayLink to process high transaction volumes reliably, remain operational during biller outages, and support future business expansion.

7\. Administrators (Admins)

Employees responsible for managing the system's configuration and operational settings. Their tasks include adding, modifying, and disabling billers and their services, as well as updating service fees, promotions, and transaction limits. They also require access to daily reports to monitor payment volumes, collected fees, agent commissions, and failed transactions.

8\. Support Employees

Employees who assist customers and investigate payment-related problems. They need to search for transactions using their unique references, review payment histories, and handle issues identified through reconciliation. They are also responsible for managing account blocking and unblocking requests and reviewing customer refund requests before approving eligible refunds.

9\. Engineering Team

The technical team responsible for developing, testing, maintaining, and deploying the PayLink system. They require a modular and maintainable architecture that makes the platform easier to extend and test. Their work includes integrating new billers, handling changes to existing APIs, and ensuring that updates to external integrations do not affect essential components such as wallet management and payment processing.


                                    **User Stories** 

* **US-01 (FR-1) — Priority: Must**   
* As a Customer,   
* I want to register for a PayLink account,   
* So that I can have a wallet and start paying utility bills.   
* **Acceptance Criteria:**   
* **• Scenario 1: Successful Registration (Happy Path)**   
* Given a person provides unique customer identification details that do not match any existing account,   
* When the person submits the registration,   
* Then a customer account is created with the basic verification level, and a wallet is associated with it showing 0.00 EGP available balance and 0.00 EGP held balance.   
* **• Scenario 2: Basic Daily Limit Applied (Happy Path)**   
* Given a customer has just completed registration,   
* When the customer's account details are viewed,   
* Then the verification level is shown as basic and the daily payment limit is 5,000 EGP.   
* **• Scenario 3: Duplicate Identification Details (Failure Path)**   
* Given a customer account already exists with a given set of unique identification details,   
* When a person attempts to register using the same identification details,   
* Then the registration is rejected with a clear reason stating the account already exists, and no new customer account or wallet is created.   
* **• Scenario 4: Missing Required Identification Details (Failure Path)**   
* Given a person is registering for a PayLink account,   
* When the person submits the registration with one or more required identification details missing,   
* Then the registration is rejected with a clear reason identifying the missing details, and no customer account or wallet is created.   
*    
* **US-02 (FR-2) — Priority: Should**   
* As a Customer,   
* I want my account to be upgraded from basic to verified,   
* So that I can pay bills up to a higher daily limit.   
* **Acceptance Criteria:**   
* **• Scenario 1: Successful Upgrade (Happy Path)**   
* Given a registered customer has a basic verification level and a daily payment limit of 5,000 EGP,   
* When the customer's account is upgraded to verified,   
* Then the verification level changes from basic to verified, and the daily payment limit becomes 30,000 EGP immediately.   
* **• Scenario 2: Higher Daily Limit Applied Immediately (Happy Path)**   
* Given a customer has just been upgraded to verified and has already paid 6,000 EGP today,   
* When the customer attempts a payment of 5,000 EGP, which is within the single-payment limits,   
* Then the payment is not rejected for exceeding the daily limit, because the total of 11,000 EGP is within the 30,000 EGP daily limit.   
* **• Scenario 3: Single-Payment Limits Unchanged (Boundary Case)**   
* Given a customer has a verified verification level,   
* When the customer attempts a single payment of 10,000.01 EGP or of 4.99 EGP,   
* Then each payment is rejected with a clear reason stating it is outside the allowed single-payment range of 5 EGP to 10,000 EGP.   
* **• Scenario 4: Already Verified Account (Failure Path)**   
* Given a customer already has a verified verification level,   
* When an upgrade to verified is requested again,   
* Then the upgrade is rejected with a clear reason stating the account is already verified, and the verification level and the 30,000 EGP daily limit remain unchanged.   
*    
* **US-03 (FR-3) — Priority: Must**   
* As a Customer,   
* I want to view my wallet's available balance, held balance, and transaction history,   
* So that I can see how much I can spend, how much is reserved for in-progress payments, and where my money has moved.   
* **Acceptance Criteria:**   
* **• Scenario 1: View Separate Balances (Happy Path)**   
* Given a registered customer has a wallet with 400.00 EGP available and 352.50 EGP held for an in-progress payment,   
* When the customer views their wallet balance,   
* Then the available balance is shown as 400.00 EGP and the held balance is shown separately as 352.50 EGP, both in EGP with exact decimal amounts.   
* **• Scenario 2: View Transaction History (Happy Path)**   
* Given a registered customer's wallet has a top-up of 500.00 EGP, a hold of 352.50 EGP, a completed payment, and a refund,   
* When the customer views their transaction history,   
* Then each wallet movement is listed with its type and exact EGP amount.   
* **• Scenario 3: New Wallet With No Activity (Boundary Case)**   
* Given a customer has just registered and has made no wallet movements,   
* When the customer views their wallet balance and transaction history,   
* Then the available balance is shown as 0.00 EGP, the held balance is shown as 0.00 EGP, and the transaction history is empty without an error.   
* **• Scenario 4: Access to Another Customer's Wallet (Failure Path)**   
* Given two registered customers, Customer A and Customer B, each have a wallet,   
* When Customer A attempts to view Customer B's wallet balance or transaction history,   
* Then the request is denied with a clear reason stating access is not permitted, and none of Customer B's balance or transaction details are shown.   
*    
* **US-04 (FR-4) — Priority: Must**   
* As a Customer,   
* I want to top up my wallet using a simulated card payment or an agent cash deposit,   
* So that I have available funds in my wallet to pay utility bills.   
* **Acceptance Criteria:**   
* **• Scenario 1: Successful Simulated Card Top-Up (Happy Path)**   
* Given a registered customer has a wallet with an available balance of 100.00 EGP,   
* When the customer tops up 250.00 EGP using a simulated card and the card authorization succeeds,   
* Then a new credit ledger entry of 250.00 EGP is created for the wallet, and the available balance, derived from the ledger, is 350.00 EGP.   
* **• Scenario 2: Successful Agent Cash Top-Up (Happy Path)**   
* Given a registered customer has a wallet with an available balance of 100.00 EGP,   
* When the customer tops up 250.00 EGP through an agent cash deposit,   
* Then a new credit ledger entry of 250.00 EGP is created for the wallet, and the available balance, derived from the ledger, is 350.00 EGP.   
* **• Scenario 3: Zero or Negative Amount (Failure Path)**   
* Given a registered customer has a wallet with an available balance of 100.00 EGP,   
* When the customer attempts a top-up of 0.00 EGP or a negative amount (for example, \-50.00 EGP) by either method,   
* Then the top-up is rejected with a clear reason stating the amount must be positive, no credit ledger entry is created, and the available balance remains 100.00 EGP.   
* **• Scenario 4: Failed Simulated Card Authorization (Failure Path)**   
* Given a registered customer has a wallet with an available balance of 100.00 EGP,   
* When the customer tops up 250.00 EGP using a simulated card and the card authorization fails,   
* Then the top-up is rejected with a clear reason stating the card authorization failed, no credit ledger entry is created, and the available balance remains 100.00 EGP.   
*    
* **US-05 (FR-5) — Priority: Must**   
* As a System,   
* I want to record an immutable ledger entry for every wallet money movement and compute balances only from those entries,   
* So that every balance is accurate, auditable, and traceable to the movements that produced it.   
* **Acceptance Criteria:**   
* **• Scenario 1: Ledger Entry Created for a Money Movement (Happy Path)**   
* Given a wallet has an available balance of 400.00 EGP and a held balance of 0.00 EGP,   
* When a hold of 352.50 EGP is placed for a payment,   
* Then a new ledger entry is recorded for the hold, and the available balance, computed from the ledger, is 47.50 EGP and the held balance is 352.50 EGP.   
* **• Scenario 2: Balances Equal the Sum of Ledger Entries (Happy Path)**   
* Given a wallet has a ledger containing a top-up of 500.00 EGP, a hold of 352.50 EGP, and the release of that hold back to the wallet,   
* When the wallet's available and held balances are computed,   
* Then the available balance equals the sum of the available-balance ledger entries (500.00 EGP), the held balance equals the sum of the held-balance ledger entries (0.00 EGP), and the amounts are exact to the cent.   
* **• Scenario 3: Existing Ledger Entries Cannot Be Changed (Failure Path)**   
* Given a wallet has existing ledger entries,   
* When an attempt is made to edit or delete an existing ledger entry, or to change a balance without a corresponding ledger entry,   
* Then the attempt is rejected, the existing ledger entries are unchanged, and the balances remain the same.   
* **• Scenario 4: Operation That Would Make the Available Balance Negative (Failure Path)**   
* Given a wallet has an available balance of 100.00 EGP,   
* When an operation requiring 150.00 EGP from the available balance is attempted,   
* Then the operation is rejected, no ledger entry is recorded for it, and the available balance remains 100.00 EGP.   
*    
* **US-06 (FR-6) — Priority: Must**   
* As an Admin,   
* I want to add a new biller and its services, including the required customer input fields and the fee rule,   
* So that PayLink can offer a new utility company to customers quickly, without affecting the billers already available.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am logged in as an Admin and no biller named "AquaCo" exists,   
* When I submit a complete form with biller name "AquaCo", category "Water", service "Water Bill", the customer input field "Subscriber Number", and the fee "2.50 EGP",   
* Then the biller and service are saved as Active, appear in the customer biller list with their input field, and are recorded in the audit log, while existing billers and in-progress payments are unaffected.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am logged in as an Admin and a biller named "AquaCo" already exists, or a required field such as the category or the fee is missing,   
* When I submit the form,   
* Then the system rejects it with a clear message naming each invalid field and the reason, saves nothing (the existing "AquaCo" biller is unchanged), and keeps my entered values on the form so I can correct them.   
*    
* **US-07 (FR-7) — Priority: Must**   
* As a Customer,   
* I want to see the list of available billers and the information each one requires from me,   
* So that I know what to prepare and can choose the right biller before starting a payment.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am a logged-in Customer and several billers are active, such as "ElectroCo" for electricity and "AquaCo" for water,   
* When I open the bill payment screen and choose "ElectroCo",   
* Then I see all active billers by category, and for ElectroCo I see the details I must enter, such as "Meter Number", before I can request my bill.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am a logged-in Customer and the Admin has disabled the biller "AquaCo",   
* When I open the list of billers,   
* Then "AquaCo" is not shown and I cannot start a payment to it, while the other active billers and their required details are still displayed normally.   
*    
* **US-08 (FR-8) — Priority: Must**   
* As a Customer,   
* I want to look up what I owe to a biller and see the bill amount, the PayLink fee, and the total before I pay,   
* So that I know exactly how much will be taken from my wallet and can decide whether to go ahead.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am a logged-in Customer and I have chosen the biller "ElectroCo",   
* When I enter my meter number and request my bill,   
* Then I see the amount due (350.00 EGP), the PayLink fee (2.50 EGP), and the total (352.50 EGP), and I can choose to continue to payment.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am a logged-in Customer and the biller cannot return my bill, for example because my meter number is not found or the biller is not responding,   
* When I enter my meter number and request my bill,   
* Then I see a clear message explaining the reason, no amount, fee, or total is shown, no payment is started, and no money is taken from my wallet, so I can correct my number or try again later.   
*    
* **US-09 (FR-9) — Priority: Must**   
* As a Customer, I want to pay a utility bill from my digital wallet, So that I can settle bills quickly and accurately.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given a basic customer (5,000.00 EGP daily limit) with 500.00 EGP available, 0.00 EGP held, and a 350.00 EGP ElectroCo bill \+ 2.50 EGP fee (352.50 EGP total, exact decimal math),   
* When the customer submits the payment and ElectroCo confirms it,   
* Then status transitions Initiated \-\> FundsHeld \-\> SentToBiller \-\> Completed (final), 352.50 EGP is charged (147.50 EGP available, 0.00 EGP held), 2.50 EGP is credited to fee income, an audit record is created, and SMS \+ push notifications are sent.   
* **• Scenario 2: Edge Case / Failure Path (Insufficient Balance)**   
* Given a customer with 300.00 EGP available and 0.00 EGP held attempting to pay 352.50 EGP,   
* When the customer submits the payment,   
* Then status transitions Initiated \-\> Rejected (final), 0.00 EGP is held, no biller request is sent, and available balance stays 300.00 EGP.   
*    
* **US-10 (FR-10) — Priority: Must**   
* As a Customer, I want a repeated payment request with the same idempotency key to return the original result, So that I am never charged twice when the app retries on a slow network.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path (Duplicate After Completed)**   
* Given a 352.50 EGP ElectroCo payment with key IDEM-1001 already Completed (leaving 147.50 EGP available, 0.00 EGP held),   
* When the app resends the same request with key IDEM-1001,   
* Then 1 payment and 1 charge exist in total (0 double charges, 0 new ledger entries), available balance stays 147.50 EGP, and the original Completed result is returned.   
* **• Scenario 2: Edge Case / Failure Path (Duplicate After Rejected)**   
* Given a 352.50 EGP payment with key IDEM-1002 already Rejected due to insufficient funds (100.00 EGP available),   
* When the app resends the same request with key IDEM-1002,   
* Then 1 payment and 0 charges exist (0 new ledger entries), available balance stays 100.00 EGP, and the original Rejected result is returned.   
*    
* **US-11 (FR-11) — Priority: Must**   
* As a System, I want every payment to follow only the valid Section 2.5 state transitions, So that payments never enter an invalid state or refund prematurely.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path (Valid Lifecycle)**   
* Given a payment created in Initiated,   
* When checks pass, funds are held, the biller is called, and the biller confirms,   
* Then the payment transitions strictly Initiated \-\> FundsHeld \-\> SentToBiller \-\> Completed and remains in Completed (final state).   
* **• Scenario 2: Edge Case / Failure Path (Invalid Transition from Unknown)**   
* Given a payment in Unknown after a biller timeout,   
* When a process attempts to move it directly Unknown \-\> Refunded,   
* Then the transition is rejected and the payment stays in Unknown until confirmed Failed.   
*    
* **US-12 (FR-12) — Priority: Must**   
* As a System, I want to hold funds before calling the biller and release them on failure, So that money is reserved during processing and returned only when the biller did not receive it.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path (Hold and Finalize)**   
* Given a customer with 500.00 EGP available and 0.00 EGP held paying 352.50 EGP to ElectroCo,   
* When checks pass and ElectroCo confirms,   
* Then 352.50 EGP moves to heldBalance (FundsHeld: 147.50 EGP available, 352.50 EGP held) before calling ElectroCo, and upon Completed converts to a final charge (147.50 EGP available, 0.00 EGP held).   
* **• Scenario 2: Edge Case / Failure Path (Biller Refuses — Release Hold)**   
* Given a 202.50 EGP AquaCo payment in SentToBiller (297.50 EGP available, 202.50 EGP held),   
* When AquaCo refuses the payment with an error code,   
* Then status moves SentToBiller \-\> Failed \-\> Refunded (final), releasing 202.50 EGP back to availableBalance (500.00 EGP available, 0.00 EGP held).   
*    
* **US-13 (FR-13) — Priority: Must**   
* As a Customer,   
* I want to have my payment status automatically re-queried when the biller does not respond within the expected time,   
* So that I can know whether my payment was successful or failed without losing money due to an uncertain payment outcome.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path — Timeout and successful retry**   
* Given a payment is in SentToBiller and the customer's funds are held,   
* When the biller does not respond within 10 seconds,   
* Then the payment transitions to Unknown, and PayLink re-queries the biller up to 3 times according to the following schedule:   
* ◦ First retry: 1 minute after the timeout.   
* ◦ Second retry: 5 minutes after the timeout.   
* ◦ Third retry: 15 minutes after the timeout.   
* If the biller later confirms the payment, the payment transitions to Completed.   
* **• Scenario 2: Edge Case / Failure Path — Confirmed payment failure**   
* Given a payment is in Unknown,   
* When the biller refuses the payment or reconciliation confirms that the biller did not receive it,   
* Then the payment transitions to Failed, and the held funds can be released according to the payment lifecycle.   
* **• Scenario 3: Edge Case — Payment remains unresolved**   
* Given a payment is in Unknown and all 3 retries have been performed without a conclusive response,   
* When the payment remains unresolved after the third retry,   
* Then PayLink stops retrying and waits for reconciliation, while the payment remains Unknown, the customer's funds remain held, and no automatic refund or release of funds occurs.   
*    
* **US-14 (FR-14) — Priority: Must**   
* As a System,   
* I want to receive and process asynchronous callbacks from TopUpNet,   
* So that payments reflect the biller's final result without duplicate financial effects.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path — Callback processing**   
* Given a payment is in SentToBiller or Unknown and TopUpNet has responded with accepted,   
* When TopUpNet sends a callback containing success or failed,   
* Then the payment transitions to Completed for success or Failed for failed. The initial accepted response alone must not mark the payment as Completed.   
* **• Scenario 2: Edge Case — Duplicate callback**   
* Given a callback has already been processed for a payment,   
* When TopUpNet sends the same callback again,   
* Then PayLink ignores and logs the duplicate without producing additional financial effects or processing the payment twice.   
*    
* **US-15 (FR-15) — Priority: Must**   
* As a Customer,   
* I want to pay bills through different providers using PayLink,   
* So that I can use one consistent payment experience regardless of each biller's communication protocol or processing behavior.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path — ElectroCo and AquaCo payments**   
* Given a customer selects ElectroCo or AquaCo to pay a bill,   
* When PayLink submits the payment to the selected biller,   
* Then:   
* ◦ ElectroCo receives the payment through REST with JSON and returns an immediate payment response.   
* ◦ AquaCo receives the payment through SOAP-style XML over HTTP, handles its different field names and error codes, and responds within approximately 2–4 seconds.   
* ◦ AquaCo rejects payments exceeding the actual bill amount.   
* ◦ Both billers provide their results through a consistent customer-facing payment experience.   
* **• Scenario 2: Normal / Happy Path — TopUpNet asynchronous payment**   
* Given a customer selects TopUpNet to make a mobile top-up,   
* When PayLink submits the payment through REST with JSON and TopUpNet responds with accepted,   
* Then PayLink does not treat the payment as Completed immediately and waits for the asynchronous callback containing success or failed to determine the final payment outcome.   
*    
* **US-16 (FR-16) — Priority: Must**   
* As a Customer,   
* I want to be charged a service fee that follows PayLink's published fee rules for each biller, including promotion periods,   
* So that I always see a correct and predictable fee before I pay, and I benefit from any free-fee promotion.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am a logged-in Customer and no promotion is running for the biller "TopUpNet" (mobile top-up),   
* When I request a mobile top-up of 50 EGP,   
* Then I see a fee of 1.00 EGP (1.5% would be only 0.75 EGP, so the minimum fee applies) and a total of 51.00 EGP, and the same fee is charged when I confirm the payment.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am a logged-in Customer and the Admin has set a promotion for "ElectroCo" with a start and end date, and today falls within those dates,   
* When I request a bill of 350.00 EGP for ElectroCo,   
* Then I see a fee of 0.00 EGP and a total of 350.00 EGP, while other billers still show their normal fees, and ElectroCo returns to its normal fee of 2.50 EGP after the end date.   
*    
* **US-17 (FR-17) — Priority: Should**   
* As an Agent,   
* I want to pay a bill on behalf of a customer and earn a commission on that payment,   
* So that customers who come to my shop can pay their bills easily, and I am rewarded for the service I provide.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am a logged-in Agent with enough balance in my wallet, and a customer asks me to pay a 350.00 EGP electricity bill for "ElectroCo",   
* When I enter the customer's meter number, confirm the total of 352.50 EGP, and the biller confirms the payment,   
* Then the payment is completed, the customer receives a receipt notification, and a commission of 1.00 EGP (40% of the 2.50 EGP fee) is credited to my wallet.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am a logged-in Agent and I have started a payment on behalf of a customer for the biller "AquaCo",   
* When the biller refuses the payment,   
* Then the payment is marked as failed, the amount held from my wallet is released back to me, the customer is told the reason, and no commission is credited to me.   
*    
* **US-18 (FR-18) — Priority: Must**   
* As a System, I want to reject payments exceeding single-payment or daily limits with a clear reason, So that account limits and financial risk rules are enforced.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path (Within Limits)**   
* Given a verified customer (30,000.00 EGP daily limit, 0.00 EGP paid today) with 12,000.00 EGP available and single-payment bounds of 5.00–10,000.00 EGP,   
* When the customer submits a 1,000.00 EGP payment,   
* Then limit checks pass and status transitions Initiated \-\> FundsHeld.   
* **• Scenario 2: Edge Case / Failure Path (Daily Limit Exceeded — Basic)**   
* Given a basic customer (5,000.00 EGP daily limit) who paid 4,800.00 EGP today with 1,000.00 EGP available,   
* When the customer submits a 300.00 EGP payment (5,100.00 EGP total),   
* Then status transitions Initiated \-\> Rejected (final) with a daily-limit reason, keeping 1,000.00 EGP available and 0.00 EGP held.   
* **• Scenario 3: Edge Case / Failure Path (Single-Payment Limit Exceeded)**   
* Given a verified customer with 15,000.00 EGP available and 0.00 EGP paid today,   
* When the customer submits a 10,000.01 EGP payment (above the 10,000.00 EGP max),   
* Then status transitions Initiated \-\> Rejected (final) with a single-limit reason, keeping 15,000.00 EGP available and 0.00 EGP held.   
*    
* **US-19 (FR-19) — Priority: Should**   
* As a System, I want to block an account for 10 minutes after more than 5 payments in 60 seconds, So that rapid suspicious payment activity is stopped automatically.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path (Within Velocity Limit)**   
* Given an unblocked account with 4 payments in the last 60 seconds and sufficient funds,   
* When it submits a 5th payment within 60 seconds,   
* Then the check passes, the account stays unblocked, and status transitions Initiated \-\> FundsHeld.   
* **• Scenario 2: Edge Case / Failure Path (Exceeding Velocity Limit)**   
* Given an unblocked account with 5 payments in the last 60 seconds,   
* When it submits a 6th payment within 60 seconds,   
* Then status transitions Initiated \-\> Rejected (final) with a velocity-limit reason, and the account is blocked for 10 minutes.   
* **• Scenario 3: Edge Case / Failure Path (Payment While Blocked)**   
* Given an account currently under the 10-minute velocity block,   
* When it submits a new payment,   
* Then status transitions Initiated \-\> Rejected (final) with an account-blocked reason, and the block remains active.   
*    
* **US-20 (FR-20) — Priority: Must**   
* As a Support Employee, I want to search a payment by its unique reference and view its full history, So that I can investigate customer inquiries and discrepancies accurately.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path (Existing Reference)**   
* Given a payment with reference REF-1001 that transitioned Initiated \-\> FundsHeld \-\> SentToBiller \-\> Completed for 352.50 EGP,   
* When the support employee searches for REF-1001,   
* Then 1 matching record is returned showing all 4 state transitions with timestamps, biller responses, and ledger entries.   
* **• Scenario 2: Edge Case / Failure Path (Non-Existent Reference)**   
* Given no payment exists with reference REF-9999,   
* When the support employee searches for REF-9999,   
* Then 0 records are returned with a clear not-found message and no data is modified.   
*    
* **US-21 (FR-21) — Priority: Should**   
* As a Support Employee,   
* I want to block and unblock a customer account,   
* So that I can stop suspicious or compromised accounts from making payments and restore access once the issue is resolved.   
* **Acceptance Criteria:**   
* **• Scenario 1: Block an Active Account (Happy Path)**   
* Given a customer account is active and not blocked,   
* When a support employee blocks the account,   
* Then the account status changes to blocked.   
* **• Scenario 2: Payment Attempt on a Blocked Account (Failure Path)**   
* Given a customer account is blocked and the wallet has enough available funds for a payment,   
* When the customer attempts to initiate a new payment,   
* Then the payment fails the fraud checks and moves immediately from Initiated to Rejected with a clear reason stating the account is blocked, and no funds are held.   
* **• Scenario 3: Blocking Preserves Balances and In-Progress Payments (Boundary Case)**   
* Given a customer has a wallet with 400.00 EGP available and 352.50 EGP held, and a payment already sent to a biller that is in the SentToBiller state,   
* When a support employee blocks the account,   
* Then the available balance remains 400.00 EGP, the held balance remains 352.50 EGP, and the in-progress payment is not cancelled or altered.   
* **• Scenario 4: Unblock a Blocked Account (Happy Path)**   
* Given a customer account is blocked,   
* When a support employee unblocks the account,   
* Then the account status changes to active, and the customer can initiate a new payment that passes the fraud checks.   
*    
* **US-22 (FR-22) — Priority: Must**   
* As a Customer,   
* I want to receive SMS and push notifications when my payment is completed or fails,   
* So that I know the actual outcome of my payment and understand the reason if it fails.   
* **Acceptance Criteria:**   
* **• Scenario 1: Successful Payment**   
* Given a customer's payment reaches the Completed state,   
* When PayLink processes the completed payment outcome,   
* Then PayLink sends both an SMS notification and a push notification informing the customer that the payment was successful.   
* **• Scenario 2: Failed Payment**   
* Given a customer's payment reaches the Failed state with a recorded failure reason,   
* When PayLink processes the failed payment outcome,   
* Then PayLink sends both an SMS notification and a push notification informing the customer that the payment failed and explaining the reason for the failure.   
* **• Scenario 3: Notification Delivery Failure**   
* Given a payment has reached the Completed or Failed state,   
* When an SMS or push notification fails to be delivered,   
* Then the payment retains its existing status, and the notification delivery failure does not affect the payment outcome or processing.   
*    
* **US-23 (FR-23) — Priority: Should**   
* As a System,   
* I want to retry failed SMS and email notifications up to 3 times and track their delivery status,   
* So that temporary provider failures can be handled without affecting completed payments.   
* **Acceptance Criteria:**   
* **• Scenario 1: Successful Retry**   
* Given an SMS or email notification fails its initial delivery attempt,   
* When a subsequent retry attempt succeeds within the maximum of 3 retries,   
* Then the notification is marked as Delivered, and its successful delivery status is recorded.   
* **• Scenario 2: Exhausted Retries**   
* Given an SMS or email notification fails its initial delivery attempt,   
* When all 3 subsequent retry attempts also fail,   
* Then the notification is marked as Undelivered, its delivery status is recorded, and the associated payment remains Completed.   
*    
* **US-24 (FR-24) — Priority: Should**   
* As an Admin,   
* I want to change fee and limit values, such as service fees and daily payment limits, from the admin configuration screen,   
* So that PayLink can respond quickly to business or regulatory changes without waiting for a system update or interrupting customers.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am logged in as an Admin and the current fee for "ElectroCo" is 2.50 EGP,   
* When I change the fee to 3.00 EGP and save,   
* Then the change is saved and recorded in the audit log with my name and the date, new bill inquiries and payments for ElectroCo use the 3.00 EGP fee immediately, and payments already in progress keep the fee the customer was shown.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am logged in as an Admin and the current daily limit for basic accounts is 5,000 EGP,   
* When I enter an invalid value, such as a negative fee or a minimum single payment higher than the maximum, and save,   
* Then the system rejects the change with a clear message explaining the problem, the existing values stay in effect, and nothing changes for customers.   
*    
* **US-25 (FR-25) — Priority: Must**   
* As a System,   
* I want to write an append-only audit log entry for every money movement and every administrative or support action,   
* So that PayLink can trace who did what, when, and why for every change to money and configuration.   
* **Acceptance Criteria:**   
* **• Scenario 1: Money Movement Is Audited (Happy Path)**   
* Given a customer has a wallet with an available balance of 100.00 EGP,   
* When the customer tops up 250.00 EGP and the top-up succeeds,   
* Then an audit log entry is written for the top-up that records who performed it (the customer), when it occurred, and why (the top-up and its method).   
* **• Scenario 2: Administrative or Support Action Is Audited (Happy Path)**   
* Given a support employee is working on a customer account that is not blocked,   
* When the support employee blocks the account,   
* Then an audit log entry is written for the block that records who performed it (the support employee), when it occurred, and why (the reason or action context).   
* **• Scenario 3: Audit Entries Cannot Be Changed or Deleted (Failure Path)**   
* Given the audit log contains existing entries,   
* When any user or process attempts to modify or delete an existing audit log entry,   
* Then the attempt is rejected and the existing entries remain exactly as written.   
* **• Scenario 4: Action Without an Audit Entry Is Not Completed (Failure Path)**   
* Given a money movement or an administrative action is about to be performed,   
* When its audit log entry cannot be written,   
* Then the action is not completed, and no balance, ledger, or configuration change remains from it.   
*    
* **US-26 (FR-26) — Priority: Should**   
* As a Support Employee,   
* I want to access daily reconciliation reports comparing PayLink's payment records with biller settlement files,   
* So that I can identify and review discrepancies between PayLink and billers.   
* **Acceptance Criteria:**   
* **• Scenario 1: Matching Payment Records**   
* Given a biller's settlement file is available for the daily reconciliation,   
* When PayLink compares its internal payment records with the settlement-file records,   
* Then a daily reconciliation report is generated showing the matching records and any identified differences.   
* **• Scenario 2: Payment Discrepancy**   
* Given PayLink records a payment as Failed, but the biller's settlement file reports it as paid,   
* When the daily reconciliation process compares both records,   
* Then the mismatch is flagged in the reconciliation report and made available for support review without automatically changing the payment status or wallet balance.   
*    
* **US-27 (FR-27) — Priority: Could**   
* As a Customer,   
* I want to request a refund for a completed payment,   
* So that I can recover my money after a completed payment is approved for a refund.   
* **Acceptance Criteria:**   
* **• Scenario 1: Refund Request Approved**   
* Given a customer has submitted a refund request for a completed payment,   
* When a support employee reviews and approves the request,   
* Then PayLink credits the customer's wallet through a ledger entry and records the approval and related action in the audit log.   
* **• Scenario 2: Refund Awaiting Approval**   
* Given a customer has submitted a refund request that has not yet been approved,   
* When the refund request is awaiting support review,   
* Then the customer's wallet is not credited.   
*    
* **US-28 (FR-28) — Priority: Could**   
* As an Admin,   
* I want to view the daily totals for each biller: payments, fees earned, commissions paid, and failures,   
* So that I can monitor PayLink's daily business, spot billers with many failures, and follow up quickly.   
* **Acceptance Criteria:**   
* **• Scenario 1: Normal / Happy Path**   
* Given I am logged in as an Admin and "ElectroCo" had 100 completed payments totaling 35,000 EGP on 20 November, with 3 failed payments,   
* When I open the daily totals screen and select 20 November,   
* Then I see ElectroCo's number and total of payments (100 and 35,000 EGP), fees earned (250.00 EGP), commissions paid to agents (40.00 EGP), and failures (3), alongside the same figures for every other biller.   
* **• Scenario 2: Edge Case / Failure Path**   
* Given I am logged in as an Admin and "AquaCo" had no payments on the selected day,   
* When I open the daily totals screen for that day,   
* Then AquaCo is still listed with zero for every figure instead of an error or a blank row, and the other billers' totals are shown normally.   
*    
* **NFRs**   
* **NFR-01: Correctness — Concurrency & Idempotency**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink shall charge each payment exactly once, regardless of duplicate requests, duplicate TopUpNet "success" callbacks, or concurrent spending from one wallet. Repeated requests with the same idempotency key return the original result. Duplicate callbacks are ignored and logged. When a wallet can fund only one of several concurrent payments, one succeeds and the rest are Rejected. Available balance never goes negative, and every balance equals the sum of its ledger entries.   
* **• Measurable Target:** 0 double charges and 0 negative balances in all test runs, and 0.00 EGP difference between each wallet balance and its ledger sum.   
* **• Verification Method (Phase 2 Proof):** Automated multi-threaded integration tests in the GitHub Actions pipeline on every push, covering duplicate requests (hard case 1), concurrent spending from one wallet (hard case 4), and duplicate TopUpNet callbacks (hard case 6). Each scenario runs 100 repetitions per run, and any failed assertion fails the pipeline.   
* **NFR-02: Correctness — Exact Monetary Precision & Ledger Integrity**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink shall represent every monetary amount (payments, fees, commissions, holds, refunds, balances) with exact decimal types and never with floating-point arithmetic. Fees (fixed, 1.5% top-up with 1 EGP minimum, tiered, promotion) and the 40% agent commission shall be calculated exactly. Every balance shall be computed solely by summing ledger entries and shall never be overwritten directly.   
* **• Measurable Target:** 0.00 EGP rounding or ledger variance across 100% of financial transactions, and 0 monetary fields stored or calculated as floating point.   
* **• Verification Method (Phase 2 Proof):** Automated unit and boundary tests in the GitHub Actions pipeline on every push, covering fee, commission, and ledger calculations with fractional EGP and piaster values (for example the 200 EGP and 200.01 EGP tier boundary, 1.5% of 33.33 EGP, and 40% of 2.50 EGP). Each test asserts that every wallet balance equals the exact sum of its ledger entries, with a difference of 0.00 EGP. A schema inspection check confirms that every monetary column uses an exact decimal type. Any failed assertion fails the pipeline.   
* **NFR-03: Performance — Payment Processing Throughput**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink must sustain processing 100 payments per second for one continuous minute against the mock billers (ElectroCo, AquaCo, and TopUpNet) without performance degradation or dropped transactions.   
* **• Measurable Target:** 100 payments/second for 60 seconds, totaling 6,000 successfully processed payments, with zero dropped transactions.   
* **• Verification Method (Phase 2 Proof):** Execute a k6 or JMeter load test against the Docker Compose stack and include the throughput, latency, and successful transaction count in the Phase 2 performance test report.   
* **NFR-04: Performance — External Biller Timeout Enforcement**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink must enforce a 10-second timeout on live biller calls. When a biller exceeds this limit, the request must abort cleanly, the associated payment must transition to Unknown, and the held money must remain reserved.   
* **• Measurable Target:** 100% of biller calls exceeding 10 seconds must abort cleanly, with the payment transitioning to Unknown within 10.5 seconds and the held balance remaining unchanged.   
* **• Verification Method (Phase 2 Proof):** Run an automated integration test against the ElectroCo mock server configured with a 12-second response delay. Verify that the request times out, the payment reaches Unknown within 10.5 seconds, and the funds remain held. Include the test results in the Phase 2 CI report.   
* **NFR-05: Resilience — Biller Fault Isolation**   
* **• Priority:** Must   
* **• Requirement Statement:** When one external biller (ElectroCo, AquaCo, or TopUpNet) is down or fails to respond within the 10-second live timeout, PayLink shall isolate the fault so payments to the remaining healthy billers continue unaffected, while payments to the unresponsive biller transition to Unknown with their funds remaining held.   
* **• Measurable Target:** 0% failure rate on payments to healthy billers while another biller is down or timing out, with payments exceeding the 10-second timeout transitioning to Unknown and keeping their funds held.   
* **• Verification Method (Phase 2 Proof):** Automated integration test in the CI pipeline simulating a complete outage on one mock biller while concurrently processing payments to the other two healthy billers. The Phase 2 test report confirms a 0% failure rate on healthy billers and verifies that timed-out payments to the failing biller transition to Unknown with their held balance intact.   
* **NFR-06: Modifiability — Plug-and-Play Biller Integration**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink shall isolate each external biller behind its own adapter inside the Biller Integration module. Adding a new biller shall touch only the Biller Integration module and configuration, and the Phase 2 ElectroCo API v2 change (new field names, pounds to piasters, signed requests) shall modify only the ElectroCo integration, without altering Wallet, Payment Processing, Fees, or Notifications.   
* **• Measurable Target:** 0 files changed in the Wallet, Payment Processing, Fees, or Notifications modules when adding a biller or implementing the ElectroCo API v2 change.   
* **• Verification Method (Phase 2 Proof):** Run a git diff between the commits before and after the ElectroCo API v2 change listing every modified file by module, and include the output in the Phase 2 report confirming changes are restricted to the ElectroCo integration with 0 files changed in Wallet, Payment Processing, Fees, and Notifications.   
* **NFR-07: Auditability — Complete Action & Money Traceability**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink shall write an audit record with who performed the action, when it happened, and why for every money movement (top-ups, holds, captures, refunds, fees, commissions) and every admin or support action (biller/service changes, fee/limit updates, account blocks/unblocks, refund approvals, reconciliation reviews).   
* **• Measurable Target:** 100% of money movements and admin/support actions have an audit record with actor, timestamp, and reason (0 missing entries).   
* **• Verification Method (Phase 2 Proof):** Automated integration tests in GitHub Actions run sample money movements and admin/support actions and assert that every event creates an audit record with actor, timestamp, and reason.   
* **NFR-08: Testability — Automated Coverage & Hard-Case Verification**   
* **• Priority:** Must   
* **• Requirement Statement:** PayLink shall structure its modules and domain logic so that unit tests, API and database integration tests, and automated tests for all 8 hard cases (including duplicate requests, timeouts, biller refusals, concurrent wallet payments, notification failures, duplicate callbacks, reconciliation mismatches, and adding a new biller) run automatically in CI, and TDD commit evidence is kept for at least 3 features.   
* **• Measurable Target:** At least 70% line coverage on domain logic, 100% pass rate on unit, integration, and all 8 hard-case tests, and TDD test-first commit history for at least 3 features.   
* **• Verification Method (Phase 2 Proof):** GitHub Actions runs all unit, integration, and hard-case tests on every push, enforces the \>= 70% domain logic line coverage check, and fails the pipeline if coverage drops below 70% or any test fails, alongside Git history inspection for the 3+ TDD features. 


              **Open Questions & Ambiguities**

| ID | User Story | Topic | Open Question |
| ----- | ----- | ----- | ----- |
| **OQ-01** | **US-01 (FR-1)** | **Identification details** | **Which details are required and must be unique (phone number, national ID, email)?** |
| **OQ-02** | **US-01 (FR-1)** | **Login credentials** | **Does registration require a password or other credentials?** |
| **OQ-03** | **US-01 (FR-1)** | **Format validation** | **What format rules apply to identification details?** |
| **OQ-04** | **US-02 (FR-2)** | **Upgrade trigger** | **Who performs the upgrade: the customer, an admin, a support employee, or an automatic check?** |
| **OQ-05** | **US-02 (FR-2)** | **Verification evidence** | **What evidence is needed to qualify for verified status?** |
| **OQ-06** | **US-02 (FR-2)** | **Downgrade** | **Can a verified customer be moved back to basic?** |
| **OQ-07** | **US-02 (FR-2)** | **Upgrade notification** | **Is the customer notified of the upgrade?** |
| **OQ-08** | **US-02 (FR-2)** | **Upgrade audit** | **Must the upgrade be recorded in the audit log?** |
| **OQ-09** | **US-03 (FR-3)** | **History ordering** | **How is transaction history ordered, paginated, or filtered?** |
| **OQ-10** | **US-03 (FR-3)** | **History fields** | **Which fields does each entry show (date, reference, description)?** |
| **OQ-11** | **US-03 (FR-3)** | **Hold display** | **Does a hold appear as one entry or as separate hold and release entries?** |
| **OQ-12** | **US-03 (FR-3)** | **Staff access** | **Can support employees or agents view a customer's wallet?** |
| **OQ-13** | **US-04 (FR-4)** | **Top-up limits** | **Is there a minimum or maximum top-up amount?** |
| **OQ-14** | **US-04 (FR-4)** | **Daily limit** | **Does a top-up count toward the daily payment limit?** |
| **OQ-15** | **US-04 (FR-4)** | **Cash deposit initiation** | **Can a customer start an agent cash top-up, or must the agent do it at their terminal?** |
| **OQ-16** | **US-05 (FR-5)** | **Corrections** | **How is a wrong ledger entry corrected?** |
| **OQ-17** | **US-05 (FR-5)** | **Entry structure** | **Does each movement create one entry or a paired entry (available and held)?** |
| **OQ-18** | **US-05 (FR-5)** | **Fee and commission entries** | **Do fee income and agent commission credits create ledger entries?** |
| **OQ-19** | **US-05 (FR-5)** | **Held balance** | **Must the held balance also never be negative?** |
| **OQ-20** | **US-05 (FR-5)** | **Rejection reporting** | **How is an attempt to alter a ledger entry reported to the actor?** |
| **OQ-21** | **US-09 (FR-9)** | **Partial bill payments** | **Are customers allowed to pay less than the inquired bill amount, or must postpaid bills be paid in full?** |
| **OQ-22** | **US-09 (FR-9)** | **Inquiry validity window** | **How long does a bill inquiry result stay valid before requiring a new inquiry?** |
| **OQ-23** | **US-10 (FR-10)** | **Key retention & scope** | **How long must idempotency keys be stored, and are they unique per customer or globally?** |
| **OQ-24** | **US-10 (FR-10)** | **Payload mismatch** | **How should the system respond if an existing key is reused with different payment details (e.g., different amount or biller)?** |
| **OQ-25** | **US-11 (FR-11)** | **Conflict with FR-27** | **Section 2.5 marks Completed as final, while FR-27 allows refunding a completed payment; should Completed \-\> Refunded be allowed or handled via a separate refund record?** |
| **OQ-26** | **US-11 (FR-11)** | **Invalid transition handling** | **What error code should be returned, and should rejected transition attempts be logged in the audit log?** |
| **OQ-27** | **US-12 (FR-12)** | **Timing of hold release** | **Is the hold released immediately within the same transaction when moving to Failed, or asynchronously?** |
| **OQ-28** | **US-13 (FR-13)** | **Retry timing basis** | **Are the 1, 5, and 15 minute retry intervals measured from the initial timeout (absolute) or from the previous retry attempt (cumulative)?** |
| **OQ-29** | **US-13 (FR-13)** | **Re-query protocol support** | **What happens if a biller times out during a re-query or does not expose a status-check endpoint?** |
| **OQ-30** | **US-13 (FR-13)** | **Customer updates while Unknown** | **Is the customer notified after each failed retry, or only when the payment enters Unknown and when a final state (Completed or Failed) is reached?** |
| **OQ-31** | **US-14 (FR-14)** | **Callback authentication** | **How does PayLink verify that an incoming TopUpNet callback is authentic (e.g., HMAC signature, shared secret, or IP allowlist)?** |
| **OQ-32** | **US-14 (FR-14)** | **Late or conflicting callbacks** | **How should PayLink handle a TopUpNet callback arriving after reconciliation already marked the payment Failed, or carrying a conflicting outcome?** |
| **OQ-33** | **US-14 (FR-14)** | **Callback wait window** | **How long should PayLink wait for TopUpNet's callback after receiving "accepted" before marking the payment Unknown or deferring to nightly reconciliation?** |
| **OQ-34** | **US-15 (FR-15)** | **NetCo batch scope** | **Since NetCo batch CSV integration is optional, how should NetCo handle the lack of live inquiry and state transitions between daily upload and next-morning result file?** |
| **OQ-35** | **US-15 (FR-15)** | **Biller error mapping** | **How should protocol-specific biller errors (such as AquaCo XML error codes for over-payment) be normalized into clear, consistent customer-facing failure reasons?** |
| **OQ-36** | **US-18 (FR-18)** | **Limit base amount** | **Do the single-payment and daily limits apply to the bill amount alone or the total including the service fee?** |
| **OQ-37** | **US-18 (FR-18)** | **Daily window & counted states** | **Does the daily limit reset at midnight (calendar day) or use a rolling 24-hour window, and do Unknown payments count toward the total?** |
| **OQ-38** | **US-19 (FR-19)** | **Counted attempts** | **Do Rejected or Failed attempts count toward the 5 payments in 60 seconds?** |
| **OQ-39** | **US-19 (FR-19)** | **Window & unblocking** | **Is the 60-second window sliding or fixed, and does the 10-minute block lift automatically?** |
| **OQ-40** | **US-20 (FR-20)** | **Sensitive data masking** | **Should support employees view raw biller responses in full, or must any sensitive fields be masked?** |
| **OQ-41** | **US-21 (FR-21)** | **Block reason** | **Must a support employee give a reason when blocking or unblocking?** |
| **OQ-42** | **US-21 (FR-21)** | **Repeated actions** | **What happens when blocking an already blocked account, or unblocking one that is not blocked?** |
| **OQ-43** | **US-21 (FR-21)** | **Blocked customer access** | **Can a blocked customer still log in, view the wallet, or top up?** |
| **OQ-44** | **US-21 (FR-21)** | **Unknown payments** | **Do payments in the Unknown state keep retrying and reconciling on a blocked account?** |
| **OQ-45** | **US-21 (FR-21)** | **Automatic block interaction** | **How does the 10-minute velocity block interact with a manual block or unblock?** |
| **OQ-46** | **US-22 (FR-22)** | **Email notification channel** | **Section 2.6 and Section 3.1 mention email alongside SMS and push, while FR-22 specifies only SMS and push; when should email notifications be sent?** |
| **OQ-47** | **US-22 (FR-22)** | **Notification content & language** | **Which fields must appear in completion and failure messages (reference, amount, fee, biller, refund status), and must notifications support Arabic, English, or both?** |
| **OQ-48** | **US-22 (FR-22)** | **Agent-assisted payment recipients** | **For agent payments (FR-17), who receives the completion and failure notifications: the customer, the agent, or both?** |
| **OQ-49** | **US-23 (FR-23)** | **Retry schedule & push scope** | **What backoff delay applies between the 3 notification retry attempts, and does the 3-retry rule also apply to failed push notifications (not only SMS and email)?** |
| **OQ-50** | **US-23 (FR-23)** | **Undelivered follow-up** | **Once a notification is marked Undelivered after 3 retries, can support manually resend it or is it only logged for visibility?** |
| **OQ-51** | **US-25 (FR-25)** | **Audit write failure** | **What happens to an action if its audit entry cannot be written?** |
| **OQ-52** | **US-25 (FR-25)** | **Meaning of "why"** | **Must a person enter a reason, or is the action context enough?** |
| **OQ-53** | **US-25 (FR-25)** | **Charges and fees** | **Are final payment charges and fee income credits audited?** |
| **OQ-54** | **US-25 (FR-25)** | **Failed attempts** | **Are rejected or failed attempts audited?** |
| **OQ-55** | **US-25 (FR-25)** | **Retention** | **How long must audit entries be kept?** |
| **OQ-56** | **US-25 (FR-25)** | **Tampering attempts** | **Is an attempt to modify or delete an entry itself audited?** |
| **OQ-57** | **US-26 (FR-26)** | **Settlement file format & cutoff** | **What file format (CSV, JSON, XML), delivery schedule, and daily cutoff time (e.g., Cairo midnight) apply to each biller's settlement file?** |
| **OQ-58** | **US-26 (FR-26)** | **Discrepancy resolution workflow** | **When reconciliation flags a mismatch (e.g., Failed in PayLink vs. Paid in settlement file), what manual actions can support perform to resolve and close it?** |
| **OQ-59** | **US-26 (FR-26)** | **Missing or malformed file** | **How should PayLink handle a delayed, missing, or malformed settlement file from a biller?** |
| **OQ-60** | **US-27 (FR-27)** | **Refund eligibility & window** | **Within how many hours or days after completion can a customer request a refund, and can utility billers reverse a settled payment?** |
| **OQ-61** | **US-27 (FR-27)** | **Fee & commission reversal** | **When support approves a refund of a Completed payment, are the service fee and any agent commission also reversed, or is only the bill amount refunded?** |
| **OQ-62** | **US-27 (FR-27)** | **Rejection & duplicate requests** | **Is the customer notified with a reason when support rejects a refund request, and can multiple refund requests be submitted for the same payment?** |

 

#                          **Decisions Made**

| ID | Topic | Decision Made | Justification |
| :---: | :---: | :---: | :---: |
| OQ-01 | Identification details | Customer registration (FR-1) requires a unique mobile phone number (used for login and SMS alerts), full name, and email address. (Class Diagram also defines nationalId, whereas the latest ER Diagram defines full\_name, unique phone\_number, and email). | Enforcing uniqueness on mobile phone number and email prevents duplicate accounts (FR-1) and ensures reliable delivery of SMS and email notifications (FR-22, FR-23), while deferring National ID collection to the KYC upgrade step (FR-2) lowers onboarding friction for basic users. |
| OQ-02 | Login credentials | Registration requires a password (stored hashed) to authenticate users across Customer, Agent, Support, and Admin roles. | A unified hashed-password authentication mechanism secures wallet access and enforces strict role-based access control across Customer, Agent, Support, and Admin endpoints without relying on external SMS OTP availability during login. |
| OQ-03 | Format validation | Registration enforces strict format validation: Egyptian mobile number (^01\[0125\]\[0-9\]{8}\$), email address (max 255 characters), full name (2–100 alphabetic/space characters), and password (minimum 8 characters with uppercase, lowercase, and digit). | Validating Egyptian mobile carrier prefixes, bounded text lengths, and strong password complexity at the API boundary prevents malformed contact records that would break SMS/email delivery and mitigates credential-stuffing attacks. |
| OQ-04 | Upgrade trigger | Only an Admin performs and approves upgrading a customer account from basic to verified (Upgrade Customer to Verified \[FR-2\]). | Restricting tier upgrades to Admins establishes clear authorization, ownership and separation of duties before raising a customer's daily spending cap sixfold from 5,000 EGP to 30,000 EGP. |
| OQ-05 | Verification evidence | Customers provide a valid 14-digit Egyptian National ID and proof of identity through an off-platform KYC compliance check before an Admin approves the upgrade to verified. | Requiring verified Egyptian National ID and off-platform KYC compliance evidence mitigates identity fraud and regulatory exposure associated with higher daily transaction limits while keeping sensitive document storage out of the core payment database. |
| OQ-06 | Downgrade | Verified status is permanent in the current release; no downgrade workflow back to basic is supported. Suspicious or compromised verified accounts are handled via account blocking (FR-21). | Avoiding a downgrade state transition simplifies limit-enforcement logic and prevents mid-day limit inconsistencies when a customer has already spent above 5,000 EGP, while account blocking (FR-21) immediately halts risky activity. |
| OQ-07 | Upgrade notification | Upon Admin approval of a verification upgrade, PayLink queues an asynchronous SMS and push notification (payment\_id \= NULL) informing the customer of their verified status and new 30,000.00 EGP daily limit. | Notifying the customer asynchronously gives immediate visibility into their upgraded 30,000.00 EGP limit while keeping notification delivery decoupled from the Admin approval transaction (NFR-05). |
| OQ-08 | Upgrade audit | Every verification upgrade automatically records an entry in the audit log (FR-25) capturing the Admin actor, timestamp, old verification level, and new verification level. | Auditing tier upgrades satisfies FR-25 and NFR-07 by creating an immutable record of who authorized the higher spending limit, when it occurred, and what changed. |
| OQ-09 | History ordering | Wallet transaction history is returned in reverse chronological order (created\_at DESC, id DESC), paginated (page and size, default 20, max 100), and filterable by entry\_type and date range. | Deterministic reverse-chronological sorting with bounded pagination ensures fast, consistent API responses as ledger entries grow while allowing customers and support staff to locate recent or specific movements quickly. |
| OQ-10 | History fields | Each ledger entry displays its entry ID, wallet ID, payment reference (payment\_id), transaction type (entry\_type), balance bucket (AVAILABLE or HELD), signed EGP amount, reason/description, and creation timestamp. | Exposing full identifiers, balance buckets, signed decimal amounts, and timestamps provides complete transparency for customers (FR-3) and enables end-to-end traceability during support and reconciliation investigations (FR-20, FR-26). |
| OQ-11 | Hold display | Hold and Release are recorded as separate immutable ledger entry types (HOLD and RELEASE) so each movement in AVAILABLE and HELD balances is explicitly traceable in transaction history. | Recording distinct HOLD and RELEASE rows preserves strict ledger immutability (FR-5) and ensures every balance calculation can be reconstructed by summing raw ledger entries (NFR-02). |
| OQ-12 | Staff access | Agents cannot view a customer's wallet balance or history. Support Employees have read-only access to view customer wallet balances and ledger entries strictly during support, account-block, refund, or reconciliation investigations. | Enforcing least-privilege access protects customer financial privacy from external shop agents while giving internal Support Employees the read-only visibility required to investigate disputes and discrepancies (FR-20, FR-26, FR-27). |
| OQ-13 | Top-up limits | Single wallet top-ups (both simulated card and agent cash deposits) must fall within configurable bounds of 10.00 EGP minimum (TOPUP\_MIN\_AMOUNT) and 10,000.00 EGP maximum (TOPUP\_MAX\_AMOUNT). | Configurable min/max top-up bounds prevent micro-transaction spam and cap single-deposit fraud exposure while allowing Admins to adjust thresholds without code changes (FR-24). |
| OQ-14 | Daily limit | Wallet top-ups do not count toward the daily payment limit; daily limits apply strictly to bill payments. | Excluding wallet funding from the daily payment cap aligns with FR-2 and FR-18 and prevents blocking customers from paying bills after funding their wallet. |
| OQ-15 | Cash deposit initiation | Agent cash top-ups are initiated by an Agent at their terminal (shop\_name, terminal\_id), whereas simulated card top-ups are initiated directly by the Customer via the Simulated Card Gateway. | Requiring an authenticated Agent terminal to initiate cash deposits ensures physical cash is collected before wallet funds are credited and records terminal metadata for accountability. |
| OQ-16 | Corrections | Ledger entries are strictly append-only (never updated or deleted); any correction requires posting a new offsetting/reversing ledger entry. | Using offsetting entries preserves a complete, tamper-evident audit trail of all historical postings and satisfies strict ledger immutability (FR-5, NFR-02). |
| OQ-17 | Entry structure | Each money movement creates paired immutable ledger postings for the AVAILABLE and HELD balance buckets (for example, \-352.50 held and \+352.50 available), linked to the same transaction reference. | Paired postings keep AVAILABLE and HELD bucket sums self-contained and exact to the cent (NFR-02) while linking both legs to a single transaction reference for atomic reconciliation. |
| OQ-18 | Fee and commission entries | Fee income is recorded as a separate credit ledger entry (FEE\_INCOME) on the PayLink platform wallet (user\_id \= NULL), and agent commission (AGENT\_COMMISSION, 40% of the fee) is recorded as a credit ledger entry only when an agent completes a payment. | Tracking platform revenue and agent commissions in the same immutable ledger ensures exact decimal accounting (NFR-02) and enables accurate daily financial reporting per biller (FR-28). |
| OQ-19 | Held balance | Both available and held balances must never become negative. | Enforcing non-negative invariants on both balance buckets prevents over-releasing or double-capturing reserved funds under concurrent requests (NFR-01). |
| OQ-20 | Rejection reporting | Ledger immutability is enforced at both the repository/API layer (no update or delete endpoints) and database layer, rejecting any alteration attempt with LEDGER\_IMMUTABLE (HTTP 405 / 403). | Defense-in-depth across the API and database layers guarantees that neither application bugs nor direct database mutations can alter historical financial records (FR-5). |
| OQ-21 | Partial bill payments | Customers must pay the full inquired bill amount; partial payments are not supported. | Requiring exact full-bill settlement avoids partial-allocation ambiguity across utility providers and matches external biller validation rules such as AquaCo's exact-amount check (FR-15). |
| OQ-22 | Inquiry validity window | A bill inquiry remains valid for 5 minutes. After expiration, PayLink requires a new inquiry before initiating payment. | A 5-minute TTL prevents customers from paying against stale bill balances or expired fee/promotion rules (FR-16, FR-24) while giving ample time to review and confirm checkout. |
| OQ-23 | Key retention & scope | Idempotency keys are unique per customer ((customer\_id, idempotency\_key)) and are retained for as long as their associated payment records are retained. | Scoping uniqueness per customer prevents cross-account key collisions, and permanent retention alongside payment records guarantees zero duplicate charges even on delayed client retries (FR-10, NFR-01). |
| OQ-24 | Payload mismatch | Reusing an existing idempotency key with different payment details (such as a different amount or biller) is rejected with a conflict response (HTTP 409), and no new payment or financial transaction is created. | Returning HTTP 409 on payload mismatch prevents client bugs or tampered retries from silently executing against stale parameters or creating unintended charges (FR-10). |
| OQ-25 | Conflict with FR-27 | Completed remains a final state per Section 2.5 (no Completed \-\> Refunded transition). Failed payments move Failed \-\> Refunded automatically upon hold release, whereas post-completion refunds (FR-27) are handled via a separate support-approved REFUND\_REQUEST record. | Keeping Completed terminal preserves Section 2.5 state-machine integrity and distinguishes pre-settlement hold releases from post-settlement support-approved wallet refunds (FR-11, FR-27). |
| OQ-26 | Invalid transition handling | Invalid payment state transitions (such as Unknown \-\> Refunded before confirmed failure) are rejected with INVALID\_STATE\_TRANSITION (HTTP 409 Conflict) without mutating balances, and rejected transition attempts are logged in AUDIT\_LOG. | Enforcing strict state-machine guards prevents premature release of held funds while the biller outcome is still unconfirmed (FR-11) and logs potential anomalies for debugging and security review. |
| OQ-27 | Timing of hold release | Once a payment transitions to Failed, Payment Processing immediately calls Accounts and Wallet within the same workflow to release the full hold via a paired ledger entry and transitions Failed \-\> Refunded. | Releasing held funds atomically upon failure eliminates any window where customer funds remain locked after a confirmed refusal and ensures immediate balance accuracy (FR-12). |
| OQ-28 | Retry timing basis | After a 10-second biller timeout sets a payment to Unknown, the 1, 5, and 15-minute re-query intervals are measured from the initial timeout (absolute schedule) before waiting for nightly reconciliation. | Measuring retry intervals from the initial timeout provides deterministic scheduling timestamps for background workers and automated CI verification tests (FR-13). |
| OQ-29 | Re-query protocol support | Biller Integration handles biller-specific status re-queries; if a re-query times out or the biller does not expose a status-check endpoint, the payment remains Unknown with funds held until nightly reconciliation resolves it. | Encapsulating re-query behavior inside each biller adapter preserves plug-and-play modularity (NFR-06) while safely keeping funds reserved until settlement files confirm the outcome (FR-13, FR-26). |
| OQ-30 | Customer updates while Unknown | The customer is notified that the payment is processing upon entering Unknown, and receives the final SMS and push notification only once a final state (Completed or Refunded after Failed) is reached. | Sending a single initial "processing" notice followed by one final outcome notice keeps the customer informed during timeout delays without spamming them on every intermediate retry (FR-13, FR-22). |
| OQ-31 | Callback authentication | Incoming TopUpNet callbacks (FR-14) are authenticated by Biller Integration using a shared secret or HMAC signature before forwarding to Payment Processing. | Cryptographic signature verification on the public webhook endpoint prevents spoofed callbacks from fraudulently marking payments as Completed or releasing held funds. |
| OQ-32 | Late or conflicting callbacks | A late refusal callback on an Unknown payment transitions it Unknown \-\> Failed \-\> Refunded. If a callback arrives after a final state is already reached, the state is not overwritten and any conflict is flagged for reconciliation review (STATE\_MISMATCH). | Resolving Unknown payments on late callbacks speeds up customer settlement while protecting terminal states from out-of-order overwrites and flagging discrepancies for Support investigation (FR-14, FR-26). |
| OQ-33 | Callback wait window | Asynchronous biller payments keep funds held while awaiting the callback; if no callback arrives within the timeout window, the payment moves to Unknown and waits for re-query or nightly reconciliation (never auto-refunded). | Transitioning timed-out asynchronous payments to Unknown rather than auto-refunding prevents financial loss if TopUpNet actually fulfilled the top-up before its callback was delayed or dropped (FR-13, FR-14). |
| OQ-34 | NetCo batch scope | NetCo uses BATCH processing mode (BATCH\_UPLOAD and BATCH\_RESULT files); payments remain in SentToBiller with funds held until the next morning's result file transitions them to Completed or Failed \-\> Refunded. | Aligning payment state with NetCo's overnight CSV batch cycle keeps customer funds safely reserved until the next-morning result file confirms settlement, without breaking synchronous biller flows (NFR-06). |
| OQ-35 | Biller error mapping | Each biller adapter in Biller Integration translates protocol-specific errors (such as AquaCo SOAP/XML fault codes) into standardized customer-facing failure reasons stored in PAYMENT.failure\_reason, while retaining the raw response in PaymentTransition.billerResponse. | Normalizing raw REST/SOAP errors inside each adapter delivers a consistent UX across billers (FR-15, NFR-06) while preserving raw technical payloads for Support diagnostics (FR-20). |
| OQ-36 | Limit base amount | Single-payment and daily limits apply to the total payment amount, including the service fee (total\_amount). | Checking limits against total\_amount matches the exact total debited from the customer's wallet and prevents fee surcharges from pushing total wallet outflows past regulatory/risk caps (FR-18). |
| OQ-37 | Daily window & counted states | The daily limit resets at midnight Cairo time. Completed and unresolved payments in FundsHeld, SentToBiller, or Unknown count toward the limit; Rejected and Failed payments do not. | Using Cairo local midnight aligns with local business operations, while counting in-flight reserved payments prevents customers from bypassing daily caps via concurrent or timed-out requests (FR-18). |
| OQ-38 | Counted attempts | All unique payment attempts count toward the velocity rule (more than 5 payments in 60 seconds), including Rejected and Failed attempts. Duplicate requests with the same idempotency key are not counted again. | Counting all unique attempts detects rapid automated probing or card/wallet testing even when attempts fail, while excluding idempotent network retries avoids penalizing legitimate users on slow connections (FR-10, FR-19). |
| OQ-39 | Window & unblocking | The 60-second velocity window is sliding, and an automatic velocity block is lifted automatically after 10 minutes (blocked\_until). | A sliding window prevents boundary-burst bypasses (e.g., 5 requests at :59 and 5 at :00), and timestamp-based automatic expiration after 10 minutes restores legitimate access without manual Support overhead (FR-19). |
| OQ-40 | Sensitive data masking | Biller adapters sanitize or mask any API credentials and authentication tokens before persisting PaymentTransition.billerResponse; Support Employees view the sanitized raw biller response in full during investigations. | Masking secrets at ingestion prevents credential leakage in logs and UI views while preserving full biller error details needed by Support Employees to resolve payment disputes (FR-20). |
| OQ-41 | Block reason | Support Employees must provide a reason when blocking or unblocking an account (FR-21), which is recorded in AUDIT\_LOG.reason. | Mandating an explicit reason satisfies FR-25 and NFR-07 by capturing human accountability ("why") for every manual account restriction change. |
| OQ-42 | Repeated actions | Blocking an already manually blocked account returns ACCOUNT\_ALREADY\_BLOCKED (HTTP 409 Conflict), and unblocking an active account returns ACCOUNT\_NOT\_BLOCKED (HTTP 409 Conflict) without creating duplicate audit entries. Escalating an active velocity block to a manual Support block is permitted. | Returning explicit 409 conflicts prevents redundant audit log clutter and alerts Support to stale UI state, while allowing escalation from a temporary velocity block to a manual block ensures security holds are not lost. |
| OQ-43 | Blocked customer access | Blocked customers can still view their wallet balance and transaction history, but cannot initiate new bill payments; in-progress SentToBiller and Unknown payments continue unaffected. | Preserving read-only visibility maintains customer transparency and avoids interrupting already-dispatched biller transactions (US-21 Scenario 3\) while immediately stopping new outbound payments. |
| OQ-44 | Unknown payments | Payments in the Unknown state continue retrying and reconciling normally on a blocked account. | Allowing Unknown payments to complete retry and reconciliation cycles ensures funds already held before the block are accurately settled or refunded rather than stranded indefinitely (FR-13, FR-21). |
| OQ-45 | Automatic block interaction | A manual Support block takes precedence over the 10-minute velocity block and remains active until Support explicitly unblocks the account. | Giving manual Support blocks precedence guarantees that an expiring 10-minute velocity timer cannot prematurely lift an ongoing fraud or compliance investigation hold (FR-19, FR-21). |
| OQ-46 | Email notification channel | For customer bill payments and failure/refund alerts, PayLink sends SMS and push notifications only; email is reserved for non-payment/account-level notification scenarios. | Reconciling FR-22 and FR-23 ensures payment alerts use immediate mobile channels (SMS and push) while keeping email active and retried for account-level communications. |
| OQ-47 | Notification content & language | Payment notifications include the biller, payment reference, bill amount, service fee, total, payment result, clear failure reason, and confirmation that the full held total was refunded on failure. Messages support Arabic and English according to the customer's preferred language. | Including itemized financial details and explicit refund confirmation builds customer trust, while Arabic/English localization serves PayLink's Egyptian user base effectively (FR-22). |
| OQ-48 | Agent-assisted payment recipients | For agent-assisted payments (FR-17), the customer receives the SMS and push receipt or failure notification, while the agent earns 40% commission upon completion. | Delivering the receipt directly to the paying customer gives them independent proof of bill settlement (US-17 Scenario 1), while the agent sees immediate status and commission updates on their terminal. |
| OQ-49 | Retry schedule & push scope | Failed notifications are queued asynchronously and retried up to 3 times across all channels (SMS, EMAIL, and PUSH) using a progressive backoff schedule of 30 seconds, 2 minutes, and 10 minutes before being marked UNDELIVERED. | Progressive backoff avoids hammering degraded third-party gateways while extending the 3-retry resilience policy uniformly across SMS, email, and push without blocking payment completion (FR-23, NFR-05). |
| OQ-50 | Undelivered follow-up | Once a notification is marked UNDELIVERED after 3 retries, it is logged for visibility only; no manual resend workflow is provided to Support. | Logging exhausted notification retries for visibility satisfies FR-23 tracking requirements without adding unnecessary manual resend complexity, since customers can view full receipts in transaction history (FR-3). |
| OQ-51 | Audit write failure | Recording an audit log entry (FR-25) is mandatory on all money movements and Admin/Support actions; if the audit write fails, the entire action is aborted and rolled back without committing financial or state changes. | Writing audit records atomically within the same database transaction guarantees NFR-07 (100% audit coverage with zero unrecorded balance or configuration mutations). |
| OQ-52 | Meaning of "why" | Manual Support and Admin actions require an explicit user-entered reason, whereas customer and system-triggered events automatically populate reason with structured action context. | Requiring free-text reasons from staff captures human intent for privileged actions (FR-21, FR-24, FR-27) while structured system descriptions avoid friction during automated customer payments (FR-25). |
| Charges and fees | Both the final wallet charge (CAPTURE) and the fee income credit (FEE\_INCOME) are recorded in the audit log, linked to the payment reference. | OQ-53 | Auditing each financial leg separately against the payment reference ensures complete traceability across customer wallets, platform revenue, and agent commissions (FR-25, NFR-07). |
| OQ-54 | Failed attempts | Rejected attempts without money movement are not recorded as financial audit events (their rejection reasons are retained in PAYMENT.failure\_reason), whereas any actual money movements associated with a Failed payment (hold/release) are audited. | Scoping financial audit logs to actual money movements and staff actions prevents high-volume rejection noise under load (NFR-03) while preserving full rejection diagnostics on the payment record. |
| OQ-55 | Retention | Audit log entries are retained permanently in append-only storage with no automated deletion or TTL job (minimum 5-year regulatory retention). | Permanent append-only retention meets financial regulatory supervision requirements (Stakeholder 4\) and ensures historical investigations are never compromised by automated purging (FR-25). |
| OQ-56 | Tampering attempts | Any blocked attempt to modify or delete an AUDIT\_LOG entry is rejected by database permissions/triggers and logged as a high-severity security event in application security logs. | Combining database-level write protection with high-severity security alerting prevents tampering (FR-25) and immediately surfaces unauthorized modification attempts to administrators. |
| OQ-57 | Settlement file format & cutoff | Reconciliation runs nightly against each biller's daily settlement file using a Cairo midnight cutoff (business\_date). Unknown payments absent from the settlement file transition Unknown \-\> Failed \-\> Refunded. Biller-specific file formats (CSV, JSON, XML) are encapsulated inside Biller Integration. | Standardizing on a Cairo midnight business\_date cutoff eliminates timezone boundary mismatches, while adapter-level file parsing preserves biller decoupling (NFR-06) and safely resolves unconfirmed Unknown payments (FR-13, FR-26). |
| OQ-58 | Discrepancy resolution workflow | Discrepancies on already-finalized payments (such as Failed in PayLink vs. Paid in the settlement file) are flagged in RECONCILIATION\_ITEM for manual Support review without automatically changing wallet balances; Support closes items by setting review\_status \= REVIEWED, reviewed\_by, and review\_note. | Prohibiting automatic balance mutations on finalized mismatches prevents unintended double debits or credits while giving Support a structured, audited review workflow to resolve disputes (FR-26, NFR-07). |
| OQ-59 | Missing or malformed file | SETTLEMENT\_FILE.status includes FAILED and MISSING. Malformed settlement files abort parsing atomically (status \= FAILED) with zero balance or state mutations and alert Admin/Support; overdue files past the nightly cutoff are marked status \= MISSING while Unknown payments remain held until the file arrives. | Atomic file validation prevents corrupted data from triggering false refunds, and keeping Unknown payments held until a missing file arrives protects PayLink from refunding payments that the biller actually settled (FR-26). |
| OQ-60 | Refund eligibility & window | Customers may submit a post-completion refund request within 7 calendar days (168 hours) of payment completion, provided no active (PENDING or APPROVED) refund request already exists for that payment. Because utility billers do not reverse settled bills via PayLink adapters, approved refunds are settled directly via wallet credit. | A 7-day eligibility window bounds post-settlement financial exposure, blocking duplicate active requests prevents double refunds, and direct wallet crediting accommodates utility billers that lack reversal APIs (FR-27). |
| OQ-61 | Fee & commission reversal | Approved FR-27 refunds credit the customer's wallet through a new audited ledger entry for the bill amount (refund\_amount) without mutating the original Completed payment state; service fees and agent commissions are not reversed. | Refunding only the principal bill amount preserves earned service fees and agent commissions for the completed processing service while keeping the original ledger and payment state immutable (FR-5, FR-27). |
| OQ-62 | Rejection & duplicate requests | When Support rejects a refund request, REFUND\_REQUEST records status \= REJECTED, decision\_note (reason), and decided\_at, and the customer is notified with the rejection reason. Multiple refund requests can be submitted for the same payment if an earlier request was rejected. | Recording and communicating the rejection reason ensures transparency for the customer, while allowing resubmission after a rejection lets customers provide corrected justification without enabling concurrent duplicate payouts (FR-27). |

