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

| ID | User Story | Topic | Open Question | Justification |
| ----- | ----- | ----- | ----- | ----- |
| **OQ-01** | **US-01 (FR-1)** | **Identification details** | **Which details are required and must be unique (phone number, national ID, email)?** | **FR-1 requires registering a customer with unique identification details, but does not specify the exact mandatory fields or database uniqueness constraints needed to prevent duplicate accounts and deliver SMS/email notifications.** |
| **OQ-02** | **US-01 (FR-1)** | **Login credentials** | **Does registration require a password or other credentials?** | **FR-1 describes account and wallet creation without defining the authentication mechanism (e.g., password, PIN, or OTP), which is necessary to secure wallet access and enforce role-based permissions.** |
| **OQ-03** | **US-01 (FR-1)** | **Format validation** | **What format rules apply to identification details?** | **Without explicit validation rules (such as Egyptian mobile format, 14-digit national ID, or RFC-compliant email), invalid customer identifiers could be stored and later cause SMS, email, or KYC verification failures.** |
| **OQ-04** | **US-02 (FR-2)** | **Upgrade trigger** | **Who performs the upgrade: the customer, an admin, a support employee, or an automatic check?** | **FR-2 states that an account can be upgraded from basic (5,000 EGP/day) to verified (30,000 EGP/day) without naming the actor or workflow trigger, leaving API authorization and UI screen ownership ambiguous.** |
| **OQ-05** | **US-02 (FR-2)** | **Verification evidence** | **What evidence is needed to qualify for verified status?** | **Raising a customer's daily limit sixfold increases financial and fraud exposure, yet the specification does not state what KYC documents or identity checks are required before granting verified status.** |
| **OQ-06** | **US-02 (FR-2)** | **Downgrade** | **Can a verified customer be moved back to basic?** | **The requirements define basic-to-verified upgrades (FR-2) and account blocking (FR-21), but do not specify whether expired documents or risk flags can downgrade an account back to the 5,000 EGP daily limit.** |
| **OQ-07** | **US-02 (FR-2)** | **Upgrade notification** | **Is the customer notified of the upgrade?** | **Notification rules in FR-22 cover payment completion and failure, leaving unclear whether account-tier changes must also trigger SMS, push, or email confirmation to inform the customer of their new 30,000 EGP limit.** |
| **OQ-08** | **US-02 (FR-2)** | **Upgrade audit** | **Must the upgrade be recorded in the audit log?** | **FR-25 mandates auditing all administrative and support actions; if an upgrade is triggered automatically or by staff, clarifying audit coverage ensures full traceability of why a higher spending limit was granted.** |
| **OQ-09** | **US-03 (FR-3)** | **History ordering** | **How is transaction history ordered, paginated, or filtered?** | **Active wallets accumulate many ledger movements over time, but FR-3 does not define sort order (e.g., newest first), page size, or date/type filters needed for predictable API responses and UI performance.** |
| **OQ-10** | **US-03 (FR-3)** | **History fields** | **Which fields does each entry show (date, reference, description)?** | **FR-3 requires displaying movement type and exact EGP amount, but omits whether timestamps, payment references, biller names, or running balances must also be shown for customer clarity and support inquiries.** |
| **OQ-11** | **US-03 (FR-3)** | **Hold display** | **Does a hold appear as one entry or as separate hold and release entries?** | **Because FR-5 records immutable ledger entries for holds, captures, and releases, the UI/API contract must clarify whether customers see each raw ledger movement or a consolidated status per payment.** |
| **OQ-12** | **US-03 (FR-3)** | **Staff access** | **Can support employees or agents view a customer's wallet?** | **FR-3 restricts customers from viewing other customers' wallets and FR-20 lets support search payments by reference, leaving undefined whether support staff or agents may view a customer's wallet balances directly.** |
| **OQ-13** | **US-04 (FR-4)** | **Top-up limits** | **Is there a minimum or maximum top-up amount?** | **FR-18 defines 5–10,000 EGP bounds for bill payments, whereas FR-4 only requires top-ups to be positive, leaving potential exposure to micro-transactions or oversized simulated card/cash deposits.** |
| **OQ-14** | **US-04 (FR-4)** | **Daily limit** | **Does a top-up count toward the daily payment limit?** | **Basic (5,000 EGP) and verified (30,000 EGP) daily limits are described as daily payment limits in FR-2 and FR-18; confirming that wallet funding is excluded prevents mistakenly blocking legitimate bill payments after a top-up.** |
| **OQ-15** | **US-04 (FR-4)** | **Cash deposit initiation** | **Can a customer start an agent cash top-up, or must the agent do it at their terminal?** | **FR-4 states that a customer can top up via agent cash deposit without specifying which actor initiates and confirms the deposit, which directly impacts authentication, agent wallet debiting, and fraud prevention.** |
| **OQ-16** | **US-05 (FR-5)** | **Corrections** | **How is a wrong ledger entry corrected?** | **Since FR-5 prohibits editing or deleting existing ledger entries, the specification must define the compensating or reversal entry workflow used to correct operational or settlement mistakes safely.** |
| **OQ-17** | **US-05 (FR-5)** | **Entry structure** | **Does each movement create one entry or a paired entry (available and held)?** | **Moving funds from available to held affects both balances simultaneously; deciding between single typed entries and double-entry paired rows determines the database schema and balance-summation query in NFR-02.** |
| **OQ-18** | **US-05 (FR-5)** | **Fee and commission entries** | **Do fee income and agent commission credits create ledger entries?** | **US-09 credits PayLink fee income and US-17 credits 40% agent commissions; clarifying whether platform revenue accounts use the same immutable ledger table ensures uniform financial auditability across FR-5 and FR-28.** |
| **OQ-19** | **US-05 (FR-5)** | **Held balance** | **Must the held balance also never be negative?** | **NFR-01 explicitly forbids negative available balances, but releasing or capturing more than was held due to a concurrency bug could drive heldBalance negative unless the same non-negative invariant is enforced.** |
| **OQ-20** | **US-05 (FR-5)** | **Rejection reporting** | **How is an attempt to alter a ledger entry reported to the actor?** | **FR-5 requires rejecting any attempt to edit or delete ledger rows, but does not specify whether immutability is enforced solely via database permissions/triggers or also exposed as a specific application error code.** |
| **OQ-21** | **US-09 (FR-9)** | **Partial bill payments** | **Are customers allowed to pay less than the inquired bill amount, or must postpaid bills be paid in full?** | **FR-15 notes that AquaCo rejects overpayments above the inquired bill, but neither FR-8 nor FR-9 states whether underpayments/partial payments are permitted or if postpaid bills must match the inquired amount exactly.** |
| **OQ-22** | **US-09 (FR-9)** | **Inquiry validity window** | **How long does a bill inquiry result stay valid before requiring a new inquiry?** | **Bill amounts and promotional fee rules (FR-16, FR-24) can change between inquiry (FR-8) and payment submission (FR-9); without a quote TTL, a customer could pay against stale bill figures or expired fee quotes.** |
| **OQ-23** | **US-10 (FR-10)** | **Key retention & scope** | **How long must idempotency keys be stored, and are they unique per customer or globally?** | **Scoping keys globally vs. per customer determines whether two customers can collide on client-generated keys, and defining a retention TTL bounds storage growth while still preventing network-retry double charges.** |
| **OQ-24** | **US-10 (FR-10)** | **Payload mismatch** | **How should the system respond if an existing key is reused with different payment details (e.g., different amount or biller)?** | **FR-10 requires returning the original result when a request is repeated with the same idempotency key, but silently returning an old result when the payload differs could mask client bugs instead of rejecting with HTTP 409/422.** |
| **OQ-25** | **US-11 (FR-11)** | **Conflict with FR-27** | **Section 2.5 marks Completed as final, while FR-27 allows refunding a completed payment; should Completed \-\> Refunded be allowed or handled via a separate refund record?** | **There is a direct contradiction between Section 2.5 (where Completed is a terminal state and Refunded is reached only from Failed) and FR-27 (post-completion refunds), which must be resolved before implementing the state machine.** |
| **OQ-26** | **US-11 (FR-11)** | **Invalid transition handling** | **What error code should be returned, and should rejected transition attempts be logged in the audit log?** | **FR-11 requires rejecting invalid state transitions (such as Unknown \-\> Refunded), but leaves undefined the API/domain error contract and whether invalid transition attempts must be recorded for security and debugging.** |
| **OQ-27** | **US-12 (FR-12)** | **Timing of hold release** | **Is the hold released immediately within the same transaction when moving to Failed, or asynchronously?** | **Releasing held funds atomically inside the same database transaction as Failed \-\> Refunded guarantees immediate consistency, whereas asynchronous release creates an intermediate window where funds remain locked after failure.** |
| **OQ-28** | **US-13 (FR-13)** | **Retry timing basis** | **Are the 1, 5, and 15 minute retry intervals measured from the initial timeout (absolute) or from the previous retry attempt (cumulative)?** | **"1, 5, and 15 minutes" can mean T+1, T+5, T+15 (15 minutes total) or T+1, T+6, T+21 (21 minutes total); automated scheduler tests require an exact timestamp interpretation.** |
| **OQ-29** | **US-13 (FR-13)** | **Re-query protocol support** | **What happens if a biller times out during a re-query or does not expose a status-check endpoint?** | **FR-13 specifies 3 status re-queries after a 10-second live timeout, but does not state the per-retry timeout duration or fallback behavior when a biller lacks an idempotent status-lookup endpoint.** |
| **OQ-30** | **US-13 (FR-13)** | **Customer updates while Unknown** | **Is the customer notified after each failed retry, or only when the payment enters Unknown and when a final state (Completed or Failed) is reached?** | **FR-22 mandates notifications on Completed and Failed, leaving unclear whether customers are alerted when a 10-second timeout leaves their funds held in Unknown or if repeated retry messages would cause notification spam.** |
| **OQ-31** | **US-14 (FR-14)** | **Callback authentication** | **How does PayLink verify that an incoming TopUpNet callback is authentic (e.g., HMAC signature, shared secret, or IP allowlist)?** | **Without webhook authentication on the public callback endpoint, an attacker could spoof a TopUpNet "success" or "failed" payload to finalize or refund held funds fraudulently.** |
| **OQ-32** | **US-14 (FR-14)** | **Late or conflicting callbacks** | **How should PayLink handle a TopUpNet callback arriving after reconciliation already marked the payment Failed, or carrying a conflicting outcome?** | **FR-14 covers duplicate identical callbacks, but does not specify how to prevent financial loss if a delayed "success" callback arrives after held funds were already released to the customer following a "failed" outcome.** |
| **OQ-33** | **US-14 (FR-14)** | **Callback wait window** | **How long should PayLink wait for TopUpNet's callback after receiving "accepted" before marking the payment Unknown or deferring to nightly reconciliation?** | **Because TopUpNet returns "accepted" synchronously and settles asynchronously, PayLink needs a defined SLA timeout so missing callbacks transition cleanly into Unknown/reconciliation rather than staying in SentToBiller forever.** |
| **OQ-34** | **US-15 (FR-15)** | **NetCo batch scope** | **Since NetCo batch CSV integration is optional, how should NetCo handle the lack of live inquiry and state transitions between daily upload and next-morning result file?** | **Unlike synchronous REST/SOAP billers, a batch CSV biller cannot perform real-time bill inquiry (FR-8) or 10-second timeout handling (NFR-04), requiring tailored rules if NetCo is included in scope.** |
| **OQ-35** | **US-15 (FR-15)** | **Biller error mapping** | **How should protocol-specific biller errors (such as AquaCo XML error codes for over-payment) be normalized into clear, consistent customer-facing failure reasons?** | **FR-15 and NFR-06 require isolating heterogeneous REST/JSON and SOAP/XML billers behind a uniform customer experience, which depends on a canonical internal error taxonomy mapped from raw biller codes.** |
| **OQ-36** | **US-18 (FR-18)** | **Limit base amount** | **Do the single-payment and daily limits apply to the bill amount alone or the total including the service fee?** | **A 10,000.00 EGP bill with a 2.50 EGP fee totals 10,002.50 EGP; boundary tests (such as 10,000.00 vs. 10,000.01 EGP in US-02 and US-18) behave differently depending on whether fees are included in limit checks.** |
| **OQ-37** | **US-18 (FR-18)** | **Daily window & counted states** | **Does the daily limit reset at midnight (calendar day) or use a rolling 24-hour window, and do Unknown payments count toward the total?** | **Timezone/reset boundaries (e.g., Cairo midnight vs. rolling 24h) and whether in-flight FundsHeld/Unknown payments reserve daily quota must be fixed so customers cannot bypass daily caps with concurrent timeouts.** |
| **OQ-38** | **US-19 (FR-19)** | **Counted attempts** | **Do Rejected or Failed attempts count toward the 5 payments in 60 seconds?** | **Counting Rejected attempts stops rapid brute-force probing, whereas counting only funded submissions targets rapid wallet draining; the fraud rule's exact trigger condition depends on which statuses increment the counter.** |
| **OQ-39** | **US-19 (FR-19)** | **Window & unblocking** | **Is the 60-second window sliding or fixed, and does the 10-minute block lift automatically?** | **A fixed 60-second bucket permits up to 10 payments across a minute boundary while a sliding window enforces a strict cap of 5, and clarifying automatic expiration determines whether a background job or timestamp check lifts the block.** |
| **OQ-40** | **US-20 (FR-20)** | **Sensitive data masking** | **Should support employees view raw biller responses in full, or must any sensitive fields be masked?** | **FR-20 requires showing biller responses in payment history, but raw XML/JSON payloads may contain subscriber PII, tokens, or signatures that should be redacted under least-privilege security practices.** |
| **OQ-41** | **US-21 (FR-21)** | **Block reason** | **Must a support employee give a reason when blocking or unblocking?** | **FR-25 requires every support audit log entry to capture "why" the action occurred; if FR-21 does not mandate a reason input from the support employee, the audit record cannot capture human intent for manual blocks/unblocks.** |
| **OQ-42** | **US-21 (FR-21)** | **Repeated actions** | **What happens when blocking an already blocked account, or unblocking one that is not blocked?** | **Defining whether repeated block/unblock calls are idempotent no-ops or return a conflict error prevents duplicate audit entries and ensures predictable support API and UI behavior.** |
| **OQ-43** | **US-21 (FR-21)** | **Blocked customer access** | **Can a blocked customer still log in, view the wallet, or top up?** | **FR-21 specifies that blocked accounts fail payment fraud checks (Initiated \-\> Rejected), but leaves unclear whether a blocked customer is locked out of login/top-ups entirely or retains read-only access to balances and history.** |
| **OQ-44** | **US-21 (FR-21)** | **Unknown payments** | **Do payments in the Unknown state keep retrying and reconciling on a blocked account?** | **US-21 Scenario 3 preserves in-progress SentToBiller payments when an account is blocked; confirming that Unknown retries (FR-13) and reconciliation (FR-26) also continue ensures held funds are not stranded indefinitely.** |
| **OQ-45** | **US-21 (FR-21)** | **Automatic block interaction** | **How does the 10-minute velocity block interact with a manual block or unblock?** | **Without precedence rules between FR-19 (temporary 10-minute block) and FR-21 (manual support block), an automatic 10-minute timer expiring could accidentally lift a permanent fraud block placed by support, or vice versa.** |
| **OQ-46** | **US-22 (FR-22)** | **Email notification channel** | **Section 2.6 and Section 3.1 mention email alongside SMS and push, while FR-22 specifies only SMS and push; when should email notifications be sent?** | **FR-23 requires retrying failed SMS and email notifications even though FR-22 triggers only SMS and push on payment outcomes, creating an inconsistency over which events actually generate email messages.** |
| **OQ-47** | **US-22 (FR-22)** | **Notification content & language** | **Which fields must appear in completion and failure messages (reference, amount, fee, biller, refund status), and must notifications support Arabic, English, or both?** | **For an Egyptian utility-payment platform operating in EGP, message templates need standardized mandatory receipt fields and localization rules (Arabic/English) to meet customer usability expectations and SMS length limits.** |
| **OQ-48** | **US-22 (FR-22)** | **Agent-assisted payment recipients** | **For agent payments (FR-17), who receives the completion and failure notifications: the customer, the agent, or both?** | **In FR-17 an agent pays from the agent's wallet on behalf of a walk-in customer (who may not even have a PayLink app for push notifications), so recipient routing and fallback channels must be explicitly defined.** |
| **OQ-49** | **US-23 (FR-23)** | **Retry schedule & push scope** | **What backoff delay applies between the 3 notification retry attempts, and does the 3-retry rule also apply to failed push notifications (not only SMS and email)?** | **Immediate retries against a degraded gateway usually fail again without a defined backoff schedule, and omitting push notifications from FR-23 leaves unclear whether push failures are retried or dropped after one attempt.** |
| **OQ-50** | **US-23 (FR-23)** | **Undelivered follow-up** | **Once a notification is marked Undelivered after 3 retries, can support manually resend it or is it only logged for visibility?** | **FR-23 records Undelivered status after 3 failed retries, but does not state whether support staff have an action to re-trigger receipts once a customer updates their phone/email or provider service recovers.** |
| **OQ-51** | **US-25 (FR-25)** | **Audit write failure** | **What happens to an action if its audit entry cannot be written?** | **Guaranteeing NFR-07 (100% audit coverage with 0 missing records) requires deciding whether audit insertion executes atomically inside the same database transaction so an audit write failure rolls back the financial/admin change.** |
| **OQ-52** | **US-25 (FR-25)** | **Meaning of "why"** | **Must a person enter a reason, or is the action context enough?** | **FR-25 requires logging "who, when, and why" for both money movements and admin/support actions; distinguishing automatic system event descriptions from mandatory staff free-text justifications affects every admin/support form.** |
| **OQ-53** | **US-25 (FR-25)** | **Charges and fees** | **Are final payment charges and fee income credits audited?** | **A single completed agent payment involves hold capture, fee income recognition, and 40% commission payout; clarifying whether each internal financial leg writes a separate audit entry or one composite entry avoids log gaps or duplication.** |
| **OQ-54** | **US-25 (FR-25)** | **Failed attempts** | **Are rejected or failed attempts audited?** | **Rejected payments (insufficient funds, velocity blocks, invalid admin updates) produce no wallet movement, yet auditing failed attempts is critical for fraud investigation, compliance reviews, and security monitoring.** |
| **OQ-55** | **US-25 (FR-25)** | **Retention** | **How long must audit entries be kept?** | **Append-only financial audit logs grow continuously under 100 payments/second throughput (NFR-03), so storage sizing and archival partitioning depend on regulatory retention requirements (e.g., 5–7 years).** |
| **OQ-56** | **US-25 (FR-25)** | **Tampering attempts** | **Is an attempt to modify or delete an entry itself audited?** | **FR-25 requires rejecting edits or deletions of audit entries, but logging the rejected tampering attempt itself provides an important security alert if an insider or compromised service tries to alter historical records.** |
| **OQ-57** | **US-26 (FR-26)** | **Settlement file format & cutoff** | **What file format (CSV, JSON, XML), delivery schedule, and daily cutoff time (e.g., Cairo midnight) apply to each biller's settlement file?** | **Payments executed near midnight will generate false-positive reconciliation mismatches unless PayLink and each external biller share an exact file schema, timezone, and daily settlement cutoff boundary.** |
| **OQ-58** | **US-26 (FR-26)** | **Discrepancy resolution workflow** | **When reconciliation flags a mismatch (e.g., Failed in PayLink vs. Paid in settlement file), what manual actions can support perform to resolve and close it?** | **FR-26 prohibits automatic balance or status changes on mismatches and routes them to support review, but leaves undefined the authorized resolution actions (e.g., manual ledger adjustment, forced state resolution, or dispute closure).** |
| **OQ-59** | **US-26 (FR-26)** | **Missing or malformed file** | **How should PayLink handle a delayed, missing, or malformed settlement file from a biller?** | **Since unresolved Unknown payments wait for daily reconciliation (FR-13), a missing or corrupted biller file needs defined alerting, retry/re-upload handling, and partial-rejection rules so held customer funds are not stuck silently.** |
| **OQ-60** | **US-27 (FR-27)** | **Refund eligibility & window** | **Within how many hours or days after completion can a customer request a refund, and can utility billers reverse a settled payment?** | **Real-world prepaid top-ups (TopUpNet) and settled utility bills often cannot be reversed downstream after settlement, so time windows and per-biller eligibility rules are needed to prevent unrecoverable PayLink losses.** |
| **OQ-61** | **US-27 (FR-27)** | **Fee & commission reversal** | **When support approves a refund of a Completed payment, are the service fee and any agent commission also reversed, or is only the bill amount refunded?** | **US-09 charges bill \+ fee and US-17 pays 40% of the fee to the agent; without a clear reversal rule, refunding the customer could leave PayLink out-of-pocket for fees/commissions or claw back an agent's balance unexpectedly.** |
| **OQ-62** | **US-27 (FR-27)** | **Rejection & duplicate requests** | **Is the customer notified with a reason when support rejects a refund request, and can multiple refund requests be submitted for the same payment?** | **FR-27 specifies wallet crediting upon refund approval, but does not prevent duplicate concurrent refund requests on the same payment (risking double refunds) or define customer notification when a request is denied.** |

 

#                          **Decisions Made**

| ID | Topic | Decision Made |
| :---: | :---: | :---: |
| OQ-01 | Identification details | Customer registration (FR-1) requires a unique mobile phone number (used for login and SMS alerts), full name, and email address. (Class Diagram also defines nationalId, whereas the latest ER Diagram defines full\_name, unique phone\_number, and email). |
| OQ-02 | Login credentials | Registration requires a password (stored hashed) to authenticate users across Customer, Agent, Support, and Admin roles. |
| OQ-03 | Format validation | Registration enforces strict format validation: Egyptian mobile number (^01\[0125\]\[0-9\]{8}\$), email address (max 255 characters), full name (2–100 alphabetic/space characters), and password (minimum 8 characters with uppercase, lowercase, and digit). |
| OQ-04 | Upgrade trigger | Only an Admin performs and approves upgrading a customer account from basic to verified (Upgrade Customer to Verified \[FR-2\]). |
| OQ-05 | Verification evidence | Customers provide a valid 14-digit Egyptian National ID and proof of identity through an off-platform KYC compliance check before an Admin approves the upgrade to verified. |
| OQ-06 | Downgrade | Verified status is permanent in the current release; no downgrade workflow back to basic is supported. Suspicious or compromised verified accounts are handled via account blocking (FR-21). |
| OQ-07 | Upgrade notification | Upon Admin approval of a verification upgrade, PayLink queues an asynchronous SMS and push notification (payment\_id \= NULL) informing the customer of their verified status and new 30,000.00 EGP daily limit. |
| OQ-08 | Upgrade audit | Every verification upgrade automatically records an entry in the audit log (FR-25) capturing the Admin actor, timestamp, old verification level, and new verification level. |
| OQ-09 | History ordering | Wallet transaction history is returned in reverse chronological order (created\_at DESC, id DESC), paginated (page and size, default 20, max 100), and filterable by entry\_type and date range. |
| OQ-10 | History fields | Each ledger entry displays its entry ID, wallet ID, payment reference (payment\_id), transaction type (entry\_type), balance bucket (AVAILABLE or HELD), signed EGP amount, reason/description, and creation timestamp. |
| OQ-11 | Hold display | Hold and Release are recorded as separate immutable ledger entry types (HOLD and RELEASE) so each movement in AVAILABLE and HELD balances is explicitly traceable in transaction history. |
| OQ-12 | Staff access | Agents cannot view a customer's wallet balance or history. Support Employees have read-only access to view customer wallet balances and ledger entries strictly during support, account-block, refund, or reconciliation investigations. |
| OQ-13 | Top-up limits | Single wallet top-ups (both simulated card and agent cash deposits) must fall within configurable bounds of 10.00 EGP minimum (TOPUP\_MIN\_AMOUNT) and 10,000.00 EGP maximum (TOPUP\_MAX\_AMOUNT). |
| OQ-14 | Daily limit | Wallet top-ups do not count toward the daily payment limit; daily limits apply strictly to bill payments. |
| OQ-15 | Cash deposit initiation | Agent cash top-ups are initiated by an Agent at their terminal (shop\_name, terminal\_id), whereas simulated card top-ups are initiated directly by the Customer via the Simulated Card Gateway. |
| OQ-16 | Corrections | Ledger entries are strictly append-only (never updated or deleted); any correction requires posting a new offsetting/reversing ledger entry. |
| OQ-17 | Entry structure | Each money movement creates paired immutable ledger postings for the AVAILABLE and HELD balance buckets (for example, \-352.50 held and \+352.50 available), linked to the same transaction reference. |
| OQ-18 | Fee and commission entries | Fee income is recorded as a separate credit ledger entry (FEE\_INCOME) on the PayLink platform wallet (user\_id \= NULL), and agent commission (AGENT\_COMMISSION, 40% of the fee) is recorded as a credit ledger entry only when an agent completes a payment. |
| OQ-19 | Held balance | Both available and held balances must never become negative. |
| OQ-20 | Rejection reporting | Ledger immutability is enforced at both the repository/API layer (no update or delete endpoints) and database layer, rejecting any alteration attempt with LEDGER\_IMMUTABLE (HTTP 405 / 403). |
| OQ-21 | Partial bill payments | Customers must pay the full inquired bill amount; partial payments are not supported. |
| OQ-22 | Inquiry validity window | A bill inquiry remains valid for 5 minutes. After expiration, PayLink requires a new inquiry before initiating payment. |
| OQ-23 | Key retention & scope | Idempotency keys are unique per customer ((customer\_id, idempotency\_key)) and are retained for as long as their associated payment records are retained. |
| OQ-24 | Payload mismatch | Reusing an existing idempotency key with different payment details (such as a different amount or biller) is rejected with a conflict response (HTTP 409), and no new payment or financial transaction is created. |
| OQ-25 | Conflict with FR-27 | Completed remains a final state per Section 2.5 (no Completed \-\> Refunded transition). Failed payments move Failed \-\> Refunded automatically upon hold release, whereas post-completion refunds (FR-27) are handled via a separate support-approved REFUND\_REQUEST record. |
| OQ-26 | Invalid transition handling | Invalid payment state transitions (such as Unknown \-\> Refunded before confirmed failure) are rejected with INVALID\_STATE\_TRANSITION (HTTP 409 Conflict) without mutating balances, and rejected transition attempts are logged in AUDIT\_LOG. |
| OQ-27 | Timing of hold release | Once a payment transitions to Failed, Payment Processing immediately calls Accounts and Wallet within the same workflow to release the full hold via a paired ledger entry and transitions Failed \-\> Refunded. |
| OQ-28 | Retry timing basis | After a 10-second biller timeout sets a payment to Unknown, the 1, 5, and 15-minute re-query intervals are measured from the initial timeout (absolute schedule) before waiting for nightly reconciliation. |
| OQ-29 | Re-query protocol support | Biller Integration handles biller-specific status re-queries; if a re-query times out or the biller does not expose a status-check endpoint, the payment remains Unknown with funds held until nightly reconciliation resolves it. |
| OQ-30 | Customer updates while Unknown | The customer is notified that the payment is processing upon entering Unknown, and receives the final SMS and push notification only once a final state (Completed or Refunded after Failed) is reached. |
| OQ-31 | Callback authentication | Incoming TopUpNet callbacks (FR-14) are authenticated by Biller Integration using a shared secret or HMAC signature before forwarding to Payment Processing. |
| OQ-32 | Late or conflicting callbacks | A late refusal callback on an Unknown payment transitions it Unknown \-\> Failed \-\> Refunded. If a callback arrives after a final state is already reached, the state is not overwritten and any conflict is flagged for reconciliation review (STATE\_MISMATCH). |
| OQ-33 | Callback wait window | Asynchronous biller payments keep funds held while awaiting the callback; if no callback arrives within the timeout window, the payment moves to Unknown and waits for re-query or nightly reconciliation (never auto-refunded). |
| OQ-34 | NetCo batch scope | NetCo uses BATCH processing mode (BATCH\_UPLOAD and BATCH\_RESULT files); payments remain in SentToBiller with funds held until the next morning's result file transitions them to Completed or Failed \-\> Refunded. |
| OQ-35 | Biller error mapping | Each biller adapter in Biller Integration translates protocol-specific errors (such as AquaCo SOAP/XML fault codes) into standardized customer-facing failure reasons stored in PAYMENT.failure\_reason, while retaining the raw response in PaymentTransition.billerResponse. |
| OQ-36 | Limit base amount | Single-payment and daily limits apply to the total payment amount, including the service fee (total\_amount). |
| OQ-37 | Daily window & counted states | The daily limit resets at midnight Cairo time. Completed and unresolved payments in FundsHeld, SentToBiller, or Unknown count toward the limit; Rejected and Failed payments do not. |
| OQ-38 | Counted attempts | All unique payment attempts count toward the velocity rule (more than 5 payments in 60 seconds), including Rejected and Failed attempts. Duplicate requests with the same idempotency key are not counted again. |
| OQ-39 | Window & unblocking | The 60-second velocity window is sliding, and an automatic velocity block is lifted automatically after 10 minutes (blocked\_until). |
| OQ-40 | Sensitive data masking | Biller adapters sanitize or mask any API credentials and authentication tokens before persisting PaymentTransition.billerResponse; Support Employees view the sanitized raw biller response in full during investigations. |
| OQ-41 | Block reason | Support Employees must provide a reason when blocking or unblocking an account (FR-21), which is recorded in AUDIT\_LOG.reason. |
| OQ-42 | Repeated actions | Blocking an already manually blocked account returns ACCOUNT\_ALREADY\_BLOCKED (HTTP 409 Conflict), and unblocking an active account returns ACCOUNT\_NOT\_BLOCKED (HTTP 409 Conflict) without creating duplicate audit entries. Escalating an active velocity block to a manual Support block is permitted. |
| OQ-43 | Blocked customer access | Blocked customers can still view their wallet balance and transaction history, but cannot initiate new bill payments; in-progress SentToBiller and Unknown payments continue unaffected. |
| OQ-44 | Unknown payments | Payments in the Unknown state continue retrying and reconciling normally on a blocked account. |
| OQ-45 | Automatic block interaction | A manual Support block takes precedence over the 10-minute velocity block and remains active until Support explicitly unblocks the account. |
| OQ-46 | Email notification channel | For customer bill payments and failure/refund alerts, PayLink sends SMS and push notifications only; email is reserved for non-payment/account-level notification scenarios. |
| OQ-47 | Notification content & language | Payment notifications include the biller, payment reference, bill amount, service fee, total, payment result, clear failure reason, and confirmation that the full held total was refunded on failure. Messages support Arabic and English according to the customer's preferred language. |
| OQ-48 | Agent-assisted payment recipients | For agent-assisted payments (FR-17), the customer receives the SMS and push receipt or failure notification, while the agent earns 40% commission upon completion. |
| OQ-49 | Retry schedule & push scope | Failed notifications are queued asynchronously and retried up to 3 times across all channels (SMS, EMAIL, and PUSH) using a progressive backoff schedule of 30 seconds, 2 minutes, and 10 minutes before being marked UNDELIVERED. |
| OQ-50 | Undelivered follow-up | Once a notification is marked UNDELIVERED after 3 retries, it is logged for visibility only; no manual resend workflow is provided to Support. |
| OQ-51 | Audit write failure | Recording an audit log entry (FR-25) is mandatory on all money movements and Admin/Support actions; if the audit write fails, the entire action is aborted and rolled back without committing financial or state changes. |
| OQ-52 | Meaning of "why" | Manual Support and Admin actions require an explicit user-entered reason, whereas customer and system-triggered events automatically populate reason with structured action context. |
| OQ-53 | Charges and fees | Both the final wallet charge (CAPTURE) and the fee income credit (FEE\_INCOME) are recorded in the audit log, linked to the payment reference. |
| OQ-54 | Failed attempts | Rejected attempts without money movement are not recorded as financial audit events (their rejection reasons are retained in PAYMENT.failure\_reason), whereas any actual money movements associated with a Failed payment (hold/release) are audited. |
| OQ-55 | Retention | Audit log entries are retained permanently in append-only storage with no automated deletion or TTL job (minimum 5-year regulatory retention). |
| OQ-56 | Tampering attempts | Any blocked attempt to modify or delete an AUDIT\_LOG entry is rejected by database permissions/triggers and logged as a high-severity security event in application security logs. |
| OQ-57 | Settlement file format & cutoff | Reconciliation runs nightly against each biller's daily settlement file using a Cairo midnight cutoff (business\_date). Unknown payments absent from the settlement file transition Unknown \-\> Failed \-\> Refunded. Biller-specific file formats (CSV, JSON, XML) are encapsulated inside Biller Integration. |
| OQ-58 | Discrepancy resolution workflow | Discrepancies on already-finalized payments (such as Failed in PayLink vs. Paid in the settlement file) are flagged in RECONCILIATION\_ITEM for manual Support review without automatically changing wallet balances; Support closes items by setting review\_status \= REVIEWED, reviewed\_by, and review\_note. |
| OQ-59 | Missing or malformed file | SETTLEMENT\_FILE.status includes FAILED and MISSING. Malformed settlement files abort parsing atomically (status \= FAILED) with zero balance or state mutations and alert Admin/Support; overdue files past the nightly cutoff are marked status \= MISSING while Unknown payments remain held until the file arrives. |
| OQ-60 | Refund eligibility & window | Customers may submit a post-completion refund request within 7 calendar days (168 hours) of payment completion, provided no active (PENDING or APPROVED) refund request already exists for that payment. Because utility billers do not reverse settled bills via PayLink adapters, approved refunds are settled directly via wallet credit. |
| OQ-61 | Fee & commission reversal | Approved FR-27 refunds credit the customer's wallet through a new audited ledger entry for the bill amount (refund\_amount) without mutating the original Completed payment state; service fees and agent commissions are not reversed. |
| OQ-62 | Rejection & duplicate requests | When Support rejects a refund request, REFUND\_REQUEST records status \= REJECTED, decision\_note (reason), and decided\_at, and the customer is notified with the rejection reason. Multiple refund requests can be submitted for the same payment if an earlier request was rejected. |

