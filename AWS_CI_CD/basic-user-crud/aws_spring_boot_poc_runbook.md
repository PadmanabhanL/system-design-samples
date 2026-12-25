# AWS Spring Boot Deployment POC — Implementation Runbook

**Region:** `ap-south-1` (Mumbai)  
**Application:** `basic-user-crud` (Spring Boot + Java)  
**Database:** Amazon RDS for PostgreSQL  
**Target outcome:** A repeatable, observable deployment on EC2, automated through GitHub Actions, with operational recovery and rollback exercises.

This document records the infrastructure already created and the remaining implementation steps. Use it as the primary runbook when resuming the exercise.

---

## 1. POC objectives and implementation sequence

We will build on the existing manual deployment rather than recreate the infrastructure.

| Order | Milestone | Outcome |
|---|---|---|
| 0 | Existing AWS foundation | VPC, public/private subnets, security groups, RDS and EC2 |
| 1 | Existing manual deployment | Spring Boot JAR runs on EC2 and connects to RDS |
| 2 | `systemd` service | Application runs in the background, starts on boot and restarts after failure |
| 3 | CloudWatch | Centralized application logs, host metrics and alarms |
| 4 | CI/CD with GitHub Actions | Build, test, deploy and verify automatically |
| 5 | Configuration and deployment security | Parameter Store/Secrets Manager, IAM least privilege and SSM |
| 6 | Failure testing and rollback | Demonstrate recovery, diagnosis and safe release practices |

**Why this order?** CI/CD should deploy to a stable service-management target. CloudWatch should be available to diagnose deployments and runtime failures. Therefore, establish `systemd`, then observability, then automate deployment.

---

## 2. Existing infrastructure — reference inventory

The following resources were created in `ap-south-1`.

### 2.1 Network

| Resource | Name / ID | Configuration |
|---|---|---|
| VPC | `staff-learning-vpc` — `vpc-0be3d08b90b1573fa` | `10.0.0.0/16`; DNS resolution and DNS hostnames enabled |
| Internet Gateway | `igw-0dbd3666b7b1a211a` | Attached to the VPC |
| Public subnet | `subnet-089f3892907db0f3e` | `10.0.0.0/20`, AZ `ap-south-1a` |
| Private subnet 1 | `subnet-024ea95170b71582b` | `10.0.128.0/20`, AZ `ap-south-1a` |
| Private subnet 2 | `subnet-0d51ba930e329f204` | `10.0.144.0/20`, AZ `ap-south-1b` |
| Public route table | `rtb-0ab8c0d4459bcbb05` | Local route plus `0.0.0.0/0` to Internet Gateway |
| Private route table | `rtb-019c6bfb8bd320c1f` | Local route only; associated with both private subnets |

The EC2 instance is in the public subnet. RDS uses the private DB subnet group. The private route table has no Internet Gateway route.

### 2.2 Security groups

| Security group | ID | Inbound rules |
|---|---|---|
| `staff-learning-ec2-sg` | `sg-0b5d04919703bd38f` | SSH TCP 22 from the user's current public IP `/32`; application TCP 8080 from the user's current public IP `/32` |
| `staff-learning-rds-sg` | `sg-066df19df8190226e` | PostgreSQL TCP 5432 **from the EC2 security group**, not from a public IP |

Outbound IPv4 traffic is currently allowed. Keep the RDS inbound rule restricted to the EC2 security group.

**Important:** The EC2 public IPv4 address was auto-assigned. It is released when the instance is stopped and may change on the next start. The SSH command and any IP-based inbound rule may need updating. A more robust later improvement is an Elastic IP, but it has an ongoing charge in some circumstances; do not allocate one just for this exercise without considering cost.

### 2.3 RDS PostgreSQL

| Setting | Current value |
|---|---|
| Identifier | `staff-learning-postgres` |
| Engine | PostgreSQL |
| Instance class | `db.t4g.micro` |
| Availability | Single-AZ |
| Region/AZ | `ap-south-1` / `ap-south-1b` |
| Database name | `postgres` |
| Username | `postgres` |
| Endpoint | `staff-learning-postgres.c1occswksiti.ap-south-1.rds.amazonaws.com` |
| Port | `5432` |
| Network | `staff-learning-vpc`, private DB subnet group |
| Security group | `staff-learning-rds-sg` |

The password is known only to the user. **Do not write it in this document, source control, shell scripts, GitHub workflow files, or application properties.**

Before relying on the database's isolation, verify in the RDS console that **Publicly accessible = No**.

### 2.4 EC2

| Setting | Current value |
|---|---|
| Name | `staff-learning-ec2` |
| Instance ID | `i-0b5d417546aed4b59` |
| OS | Amazon Linux 2023, x86_64 |
| Instance type | `t3.micro` |
| Private IP | `10.0.5.107` |
| Previously assigned public IP | `13.206.237.246` (may change after stop/start) |
| Security group | `staff-learning-ec2-sg` |
| Java | Amazon Corretto 21.0.13.1 LTS |
| Application directory | `/home/ec2-user/apps/basic-user-crud` |

SSH key on the Windows machine:

```text
C:\Users\ADMIN\Downloads\staff-aws-poc.pem
```

From PowerShell:

```powershell
cd C:\Users\ADMIN\Downloads
ssh -i ".\staff-aws-poc.pem" ec2-user@<CURRENT_EC2_PUBLIC_IP>
```

### 2.5 Application

Local project directory:

```text
D:\Practice\system-design-samples\AWS_CI_CD\basic-user-crud
```

Uploaded artifact:

```text
basic-user-crud-0.0.1-SNAPSHOT.jar
```

EC2 copy:

```text
/home/ec2-user/apps/basic-user-crud/basic-user-crud-0.0.1-SNAPSHOT.jar
```

The application listens on port `8080`. It successfully connected to RDS, initialized Hibernate, and created the `users` table. The application was previously started in the foreground with:

```bash
java -jar basic-user-crud-0.0.1-SNAPSHOT.jar
```

The application's `application.properties` was changed to externalize database configuration:

```properties
spring.application.name=basic-user-crud
spring.datasource.url=${DB_URL:jdbc:postgresql://localhost:5432/postgres}
spring.datasource.username=${DB_USERNAME:postgres}
spring.datasource.password=${DB_PASSWORD}
spring.datasource.driver-class-name=org.postgresql.Driver
server.port=8080
spring.jpa.hibernate.ddl-auto=update
spring.jpa.show-sql=true
spring.jpa.properties.hibernate.format_sql=true
```

The `DB_URL` and `DB_USERNAME` defaults are for local convenience. For deployment, provide the real values through the service environment. Never put the password in this file.

---

## 3. Cost-aware pause and resume procedure

The EC2 instance and RDS instance are separate billable resources. Stopping EC2 does **not** stop RDS.

### 3.1 Pause the POC

1. Stop the Spring Boot process if it is running in the foreground (`Ctrl+C` in that terminal).
2. In **EC2 → Instances**, select `staff-learning-ec2` and choose **Instance state → Stop instance**.
3. In **RDS → Databases**, select `staff-learning-postgres` and choose **Actions → Stop temporarily**.
4. Wait for both resources to show `Stopped`.

Cost notes:

- Stopped EC2 does not incur instance compute charges, but its EBS volume continues to incur storage charges.
- A stopped RDS instance does not incur DB instance compute charges, but database storage and applicable backup storage charges continue.
- RDS can remain stopped for at most seven consecutive days; AWS automatically starts it again after that period.
- Public IPv4 assigned automatically to EC2 is released on stop.
- Do not delete the DB or EBS volume if you want to resume with the existing data and JAR.

For a pause longer than seven days, consider taking and verifying an RDS snapshot, then deleting the DB instance and recreating it later. That is a separate lifecycle exercise; do not delete it without confirming the snapshot and understanding restore steps.

### 3.2 Resume the POC

1. Start RDS and wait until its status is `Available`.
2. Start EC2 and wait for instance status checks to pass.
3. Copy the **new** EC2 public IPv4 address from the EC2 console.
4. Update the EC2 security group's SSH and application inbound source IP if your own public IP has changed.
5. SSH using the new EC2 public IP.
6. Verify the database endpoint and connectivity.
7. Continue with the implementation steps below.

---

## 4. Milestone 1 — Convert the application into a `systemd` service

### Why `systemd`?

A foreground `java -jar` process is tied to the SSH session/terminal. It is not a durable service-management setup.

`systemd` provides:

- Background service lifecycle management.
- Automatic start at OS boot.
- Restart policy after process failure.
- Centralized service status and journal logs.
- A consistent target for CI/CD to restart after deploying a new JAR.

### 4.1 Start resources and reconnect

Resume EC2 and RDS using section 3.2. SSH into EC2.

Confirm Java:

```bash
java -version
```

Confirm the JAR exists:

```bash
ls -lh /home/ec2-user/apps/basic-user-crud/
```

If the JAR is missing, stop and investigate before continuing; do not silently build a different artifact.

### 4.2 Stop any manually running copy

If the old foreground process is still running, use `Ctrl+C` in its terminal. Check for another process:

```bash
pgrep -af 'basic-user-crud|java'
```

Do not kill unrelated Java processes. If the old app process is still running, identify its PID and stop only that process.

### 4.3 Create a dedicated service environment file

Create a root-owned environment file so the database password is not stored in the JAR or the service unit.

```bash
sudo install -d -m 0750 /etc/basic-user-crud
sudo vi /etc/basic-user-crud/application.env
```

Add the following, substituting the actual password locally in the editor:

```text
DB_URL=jdbc:postgresql://staff-learning-postgres.c1occswksiti.ap-south-1.rds.amazonaws.com:5432/postgres
DB_USERNAME=postgres
DB_PASSWORD=<ENTER_THE_RDS_PASSWORD>
```

Protect it:

```bash
sudo chown root:root /etc/basic-user-crud/application.env
sudo chmod 600 /etc/basic-user-crud/application.env
```

Do not run commands that print the file contents into logs or paste the password into chat. This file is a learning-stage secret-management approach; later we will replace it with retrieval from AWS Systems Manager Parameter Store or Secrets Manager.

### 4.4 Create the `systemd` unit

```bash
sudo vi /etc/systemd/system/basic-user-crud.service
```

Add:

```ini
[Unit]
Description=Basic User CRUD Spring Boot Application
Wants=network-online.target
After=network-online.target

[Service]
Type=simple
User=ec2-user
WorkingDirectory=/home/ec2-user/apps/basic-user-crud
EnvironmentFile=/etc/basic-user-crud/application.env
ExecStart=/usr/bin/java -jar /home/ec2-user/apps/basic-user-crud/basic-user-crud-0.0.1-SNAPSHOT.jar
SuccessExitStatus=143
Restart=on-failure
RestartSec=10
TimeoutStopSec=30

[Install]
WantedBy=multi-user.target
```

Notes:

- `User=ec2-user` avoids running the application as root.
- `WorkingDirectory` sets the application's working directory.
- `EnvironmentFile` injects DB settings into the process.
- `Restart=on-failure` restarts the process after an abnormal failure, not after an intentional clean stop.
- `WantedBy=multi-user.target` allows startup during normal boot.

### 4.5 Enable and start the service

```bash
sudo systemctl daemon-reload
sudo systemctl enable basic-user-crud
sudo systemctl start basic-user-crud
```

Check status:

```bash
sudo systemctl status basic-user-crud --no-pager
```

Follow logs:

```bash
sudo journalctl -u basic-user-crud -f
```

Stop following logs with `Ctrl+C`; this does not stop the service.

### 4.6 Verify the application

From EC2:

```bash
curl -i http://localhost:8080/
```

Use the actual health or API endpoint exposed by the application if `/` is not mapped.

From the Windows machine, test the public endpoint using the current EC2 public IP and an actual application endpoint:

```powershell
curl.exe -i http://<CURRENT_EC2_PUBLIC_IP>:8080/<YOUR_ENDPOINT>
```

If the application has Spring Boot Actuator and its health endpoint is enabled, test `/actuator/health`. Do not assume Actuator is present or enabled unless you have added and configured it.

### 4.7 Test service recovery

First, restart normally:

```bash
sudo systemctl restart basic-user-crud
sudo systemctl is-active basic-user-crud
```

Then test automatic process recovery in a controlled way:

1. Find the service's main PID:

   ```bash
   systemctl show -p MainPID --value basic-user-crud
   ```

2. Send a termination signal to that PID (only the service PID):

   ```bash
   sudo kill -9 <MAIN_PID>
   ```

3. Wait at least 10 seconds and inspect:

   ```bash
   sudo systemctl status basic-user-crud --no-pager
   sudo journalctl -u basic-user-crud --since "5 minutes ago"
   ```

4. Verify the application endpoint again.

Expected result: `systemd` detects the abnormal process exit and attempts to restart the service.

Also test reboot recovery during a suitable window:

```bash
sudo reboot
```

Reconnect after the instance is available, then verify:

```bash
sudo systemctl is-enabled basic-user-crud
sudo systemctl is-active basic-user-crud
```

**Milestone 1 is complete when** the app runs as a service, starts after reboot, restarts after a process crash, and does not depend on an SSH terminal remaining open.

---

## 5. Milestone 2 — CloudWatch observability

### 5.1 Understand the two metric sources

CloudWatch already receives several EC2 infrastructure metrics by default, such as CPU utilization, network traffic and disk I/O. These basic metrics do **not** automatically provide the guest OS memory utilization and filesystem usage you typically want.

The **CloudWatch Agent** runs inside EC2 and can collect:

- Memory utilization.
- Filesystem disk usage.
- Additional OS metrics.
- Application log files.

For this POC, send the `systemd` journal or an application log file to CloudWatch. Start with one log source to avoid duplicate ingestion.

### 5.2 Create an EC2 IAM role for CloudWatch Agent

In IAM:

1. Create a role trusted by **EC2**.
2. Attach the AWS-managed policy `CloudWatchAgentServerPolicy` for this learning exercise.
3. Name it, for example, `staff-learning-ec2-cloudwatch-role`.
4. Attach the role to the EC2 instance through **EC2 → Actions → Security → Modify IAM role**.

The instance role allows the agent to publish metrics and logs without storing access keys on the instance.

For production, review and reduce permissions to the exact resources and actions required.

### 5.3 Install the CloudWatch Agent

On Amazon Linux 2023, connect over SSH and run:

```bash
sudo dnf install -y amazon-cloudwatch-agent
```

Confirm:

```bash
/opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a status
```

If the package name is not available in the configured repositories, use the current AWS documentation for installing the CloudWatch Agent on Amazon Linux 2023 rather than downloading an arbitrary package.

### 5.4 Choose the application log source

For the first pass, use the `systemd` journal as the operational source of truth:

```bash
sudo journalctl -u basic-user-crud --since "10 minutes ago"
```

The CloudWatch Agent supports log file collection. A straightforward alternative is to configure Spring Boot to write to a dedicated file, for example:

```properties
logging.file.name=/var/log/basic-user-crud/application.log
```

If using a file:

1. Create the directory.
2. Ensure the `ec2-user` service account can write to it.
3. Configure the CloudWatch Agent to collect that file.
4. Keep log rotation and retention in mind.

Example:

```bash
sudo install -d -o ec2-user -g ec2-user -m 0750 /var/log/basic-user-crud
```

Do not collect both the same application output through journald and a file unless you intentionally want duplicate events.

### 5.5 Configure CloudWatch Agent

Create a configuration file:

```bash
sudo vi /opt/aws/amazon-cloudwatch-agent/etc/amazon-cloudwatch-agent.json
```

Example configuration for memory, disk and an application log file:

```json
{
  "agent": {
    "metrics_collection_interval": 60,
    "run_as_user": "root"
  },
  "metrics": {
    "namespace": "StaffLearning/EC2",
    "append_dimensions": {
      "InstanceId": "${aws:InstanceId}"
    },
    "metrics_collected": {
      "mem": {
        "measurement": [
          "mem_used_percent"
        ],
        "metrics_collection_interval": 60
      },
      "disk": {
        "measurement": [
          "used_percent"
        ],
        "resources": [
          "/"
        ],
        "metrics_collection_interval": 60
      }
    }
  },
  "logs": {
    "logs_collected": {
      "files": {
        "collect_list": [
          {
            "file_path": "/var/log/basic-user-crud/application.log",
            "log_group_name": "/staff-learning/basic-user-crud",
            "log_stream_name": "{instance_id}/application",
            "timezone": "UTC"
          }
        ]
      }
    }
  }
}
```

If you choose journald instead of a file, do not use the file collection entry above unchanged. Configure a supported journal collection method or use a file output for this first exercise.

Start the agent with the configuration:

```bash
sudo /opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl \
  -a fetch-config \
  -m ec2 \
  -c file:/opt/aws/amazon-cloudwatch-agent/etc/amazon-cloudwatch-agent.json \
  -s
```

Check status and agent logs:

```bash
sudo /opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a status
sudo tail -n 100 /opt/aws/amazon-cloudwatch-agent/logs/amazon-cloudwatch-agent.log
```

### 5.6 Verify in the AWS console

Open **CloudWatch → Logs → Log groups** and verify:

```text
/staff-learning/basic-user-crud
```

Open the log stream and confirm application startup and request logs appear.

Open **CloudWatch → Metrics → All metrics → StaffLearning/EC2** and verify memory and disk metrics appear for the EC2 instance.

Also inspect **EC2 → Per-instance metrics** or CloudWatch's `AWS/EC2` namespace for CPU utilization and network metrics.

### 5.7 Configure log retention

Set a finite retention period for the log group (for example, 7 or 14 days for this POC). CloudWatch Logs can incur ingestion and storage charges. Avoid leaving high-volume logs indefinitely.

Do not log passwords, access tokens, session cookies, database connection secrets or sensitive user data.

### 5.8 Create a basic alarm

In **CloudWatch → Alarms → Create alarm**:

- Metric: `AWS/EC2` → `Per-Instance Metrics` → `CPUUtilization`.
- Instance: `staff-learning-ec2`.
- Threshold: for example, CPU greater than 70% for 5 minutes.
- Missing data: choose a behavior appropriate to the alarm; understand that a stopped instance may produce missing metrics.
- Notification: optionally create an SNS topic and subscribe an email address.

Create a second alarm for memory utilization using the custom `StaffLearning/EC2` namespace.

**Milestone 2 is complete when** logs and memory/disk metrics arrive in CloudWatch, CPU can be inspected, log retention is configured, and at least one alarm is in place.

---

## 6. Milestone 3 — CI/CD using GitHub Actions

### 6.1 Target pipeline

The intended workflow is:

```text
Developer pushes to GitHub
        |
        v
GitHub Actions
        |
        +--> Checkout source
        +--> Set up Java
        +--> Run tests
        +--> Build executable JAR
        |
        v
Deploy artifact to EC2
        |
        +--> Place new JAR
        +--> Restart systemd service
        +--> Verify service and health endpoint
        |
        v
Deployment result
```

We will first implement a simple deployment, then improve its security and rollback characteristics.

### 6.2 Prepare the repository

1. Commit the application source and Maven wrapper.
2. Ensure the generated `target/` directory is ignored.
3. Ensure passwords, private keys, `.pem` files, keystores, certificates containing private keys and local environment files are ignored.
4. Check the complete staged change before committing:

```powershell
git status
git diff --cached
```

A `.gitignore` should include patterns appropriate to the repository, for example:

```gitignore
target/
.env
.env.*
*.pem
*.key
*.p12
*.pfx
*.jks
*.keystore
certificates/
```

Do not blindly ignore public certificates if the project intentionally needs them; private keys and secret material must never be committed. If a secret was committed previously, deleting the file in a later commit is insufficient: rotate the secret and remove it from repository history where appropriate.

### 6.3 Create a deployment user or choose a deployment mechanism

For a first learning pass, deployment can use SSH with a dedicated restricted deployment identity. Do not use the personal private key as a long-term CI/CD credential.

Store the SSH private key as a GitHub Actions secret only if using SSH deployment. Restrict the key and its corresponding EC2 access as much as practical.

**Preferred later improvement:** use AWS Systems Manager (SSM) and GitHub OIDC to obtain short-lived AWS credentials, avoiding long-lived AWS access keys and inbound SSH for deployment. This requires:
- An EC2 instance profile with the appropriate SSM managed-instance permissions.
- SSM Agent connectivity and the instance showing as managed.
- A GitHub OIDC identity provider in IAM.
- A narrowly scoped IAM role trusted by the specific GitHub repository/branch.
- A deployment command or SSM document with controlled permissions.

We will implement the simplest working pipeline first, then migrate to OIDC + SSM as a security improvement.

### 6.4 Add GitHub repository secrets (SSH learning approach)

In the GitHub repository:

**Settings → Secrets and variables → Actions → New repository secret**

Potential secrets/variables:

| Name | Type | Purpose |
|---|---|---|
| `EC2_HOST` | Variable or secret | Current EC2 public IP/DNS; changes after stop/start unless using Elastic IP |
| `EC2_USER` | Variable | `ec2-user` or the dedicated deployment user |
| `EC2_SSH_PRIVATE_KEY` | Secret | Dedicated private deployment key |
| `EC2_APP_DIR` | Variable | `/home/ec2-user/apps/basic-user-crud` |

Do not add the RDS password to GitHub Actions. The application already reads it from the EC2 environment file, so the pipeline should only replace the JAR and restart the service.

### 6.5 Add a workflow

Create:

```text
.github/workflows/deploy.yml
```

Illustrative workflow (review the JAR filename and health endpoint against the actual project before enabling it):

```yaml
name: Build and Deploy

on:
  push:
    branches:
      - main
  workflow_dispatch:

permissions:
  contents: read

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '21'
          cache: maven

      - name: Build and test
        run: ./mvnw --batch-mode clean verify

      - name: Upload JAR artifact
        uses: actions/upload-artifact@v4
        with:
          name: application-jar
          path: target/basic-user-crud-0.0.1-SNAPSHOT.jar
          if-no-files-found: error

  deploy:
    needs: build
    runs-on: ubuntu-latest
    environment: production
    steps:
      - name: Download JAR artifact
        uses: actions/download-artifact@v4
        with:
          name: application-jar
          path: dist

      - name: Configure SSH
        env:
          EC2_SSH_PRIVATE_KEY: ${{ secrets.EC2_SSH_PRIVATE_KEY }}
        run: |
          install -m 700 -d ~/.ssh
          printf '%s\n' "$EC2_SSH_PRIVATE_KEY" > ~/.ssh/deploy_key
          chmod 600 ~/.ssh/deploy_key
          ssh-keyscan -H "${{ vars.EC2_HOST }}" >> ~/.ssh/known_hosts

      - name: Copy artifact
        run: |
          scp -i ~/.ssh/deploy_key \
            dist/basic-user-crud-0.0.1-SNAPSHOT.jar \
            "${{ vars.EC2_USER }}@${{ vars.EC2_HOST }}:${{ vars.EC2_APP_DIR }}/basic-user-crud-0.0.1-SNAPSHOT.jar.new"

      - name: Activate deployment
        run: |
          ssh -i ~/.ssh/deploy_key \
            "${{ vars.EC2_USER }}@${{ vars.EC2_HOST }}" \
            'cd /home/ec2-user/apps/basic-user-crud && \
             mv basic-user-crud-0.0.1-SNAPSHOT.jar.new basic-user-crud-0.0.1-SNAPSHOT.jar && \
             sudo systemctl restart basic-user-crud && \
             sudo systemctl is-active --quiet basic-user-crud'
```

Important implementation notes:

- The sample assumes the Maven wrapper is executable on Linux. If it is not, commit its executable bit or use `chmod +x mvnw` in the workflow.
- The sample uses fixed artifact naming to match the existing project. If the Maven artifact version changes, update the workflow or use a version-independent artifact path.
- `ssh-keyscan` obtains a host key at runtime; for a stronger supply-chain/security posture, pin and verify the EC2 host key rather than trusting an unverified scan.
- `EC2_HOST`, `EC2_USER` and `EC2_APP_DIR` above are GitHub Actions **variables** (`vars.*`). The private key is a **secret** (`secrets.*`).
- The deployment user must be able to write to the application directory and restart only this service. Avoid broad passwordless sudo. Configure a narrowly scoped sudoers rule if required.
- The workflow's restart step assumes the service unit and environment file already exist on EC2.
- This is a learning baseline, not a zero-downtime deployment. It replaces the running JAR and restarts the service.

### 6.6 Make deployment safer with a backup

Before replacing the current JAR, preserve the previous one. For example, change the remote activation step to:

```bash
cd /home/ec2-user/apps/basic-user-crud
cp -f basic-user-crud-0.0.1-SNAPSHOT.jar basic-user-crud-0.0.1-SNAPSHOT.jar.previous
mv basic-user-crud-0.0.1-SNAPSHOT.jar.new basic-user-crud-0.0.1-SNAPSHOT.jar
sudo systemctl restart basic-user-crud
```

If health verification fails, restore the previous JAR and restart the service:

```bash
cd /home/ec2-user/apps/basic-user-crud
cp -f basic-user-crud-0.0.1-SNAPSHOT.jar.previous basic-user-crud-0.0.1-SNAPSHOT.jar
sudo systemctl restart basic-user-crud
```

A production-grade pipeline should automate this rollback and fail the workflow if the health check does not succeed. Also consider immutable, versioned release directories rather than overwriting a single JAR.

### 6.7 Add a real health check

A systemd `active` status only proves that the process is running. It does not prove the application can serve requests or reach its dependencies.

Add Spring Boot Actuator if appropriate:

- Add `spring-boot-starter-actuator`.
- Expose only the required health endpoint.
- Do not expose all actuator endpoints publicly.
- Configure health probes thoughtfully; decide whether database health should affect readiness.
- Restrict access to operational endpoints.

Then have the workflow poll the endpoint after restart, for example:

```bash
for attempt in $(seq 1 12); do
  if curl --fail --silent http://localhost:8080/actuator/health; then
    exit 0
  fi
  sleep 5
done

sudo journalctl -u basic-user-crud --since "10 minutes ago" --no-pager
exit 1
```

Run the check on EC2 through SSH or use a suitable external health-check mechanism. Do not expose Actuator broadly just to make the workflow convenient.

**Milestone 3 is complete when** a push to the intended branch triggers tests, creates the JAR, deploys it, restarts the service and verifies application health.

---

## 7. Milestone 4 — Improve configuration and deployment security

After the initial pipeline works, improve the security model.

### 7.1 Move secrets to AWS Parameter Store or Secrets Manager

The current `/etc/basic-user-crud/application.env` file is a useful first step because the password is outside source control, but it is still a manually managed static secret on the host.

Next:
1. Store the DB password as a `SecureString` in Systems Manager Parameter Store or as a secret in Secrets Manager.
2. Attach an EC2 instance profile with permission to read only that parameter/secret.
3. Grant decrypt permission only for the required KMS key if using a customer-managed key.
4. Retrieve the secret at service startup using a controlled mechanism.
5. Avoid printing secret values in shell output, logs or process arguments.
6. Rotate the DB password and verify the service can recover.

Parameter Store is a good learning option for a small POC. Secrets Manager provides managed rotation integrations and additional secret lifecycle features, with a different cost model.

### 7.2 Use GitHub OIDC rather than static AWS keys

For AWS API deployment through GitHub Actions:
1. Configure GitHub as an OIDC identity provider in IAM.
2. Create a role whose trust policy restricts the GitHub organization/repository and branch or environment.
3. Grant only the deployment permissions required.
4. Use GitHub's OIDC token exchange to obtain temporary credentials.
5. Prefer SSM Run Command for deployment rather than opening SSH to GitHub-hosted runner IP ranges.

Do not create broad `AdministratorAccess` permissions for the workflow.

### 7.3 Restrict network access

The current app inbound rule allows port 8080 from the user's public IP for direct testing. For a more realistic architecture:
- Put an Application Load Balancer in front of EC2.
- Allow application traffic to EC2 only from the ALB security group.
- Expose HTTPS at the ALB using an ACM certificate.
- Remove public SSH when SSM access is working.
- Keep RDS private and allow 5432 only from the application security group.

This is a later extension, not a prerequisite for the initial CI/CD milestone.

---

## 8. Milestone 5 — Operational and failure testing

Run these tests deliberately and record the expected result, actual result, evidence and remediation.

| Test | Action | Expected observation |
|---|---|---|
| Service restart | `sudo systemctl restart basic-user-crud` | Service returns to active and health endpoint succeeds |
| Process crash | Kill only the service's main PID | `systemd` restarts the process; logs show restart |
| EC2 reboot | `sudo reboot` | Service starts automatically after boot |
| Invalid DB password | Temporarily use an invalid password in a controlled test, then restore it | Startup/connectivity fails; logs identify DB authentication issue; no secret is logged |
| RDS unavailable | Use a planned maintenance/test window; do not delete the DB | App behavior and recovery are observed |
| High CPU | Run a controlled load test | CPU metric and alarm behavior can be observed |
| High memory | Use a controlled test only | Agent metric appears; alarm threshold can be validated |
| Bad release | Deploy a deliberately failing build in a safe test window | Health check fails; pipeline reports failure and rollback is exercised |
| Network restriction | Temporarily test a restrictive security-group rule with a recovery path | Connectivity failure is diagnosed through network and app evidence |

Do not run destructive tests against data you need. Back up the database before schema or migration experiments.

### Evidence to capture

- EC2 instance and network configuration.
- RDS private accessibility and security group.
- `systemctl status` output.
- `journalctl` logs.
- CloudWatch log stream and metrics.
- CloudWatch alarm state/history.
- GitHub Actions successful and failed runs.
- Rollback result and health-check output.

Redact account IDs, public IPs where appropriate, passwords, tokens and private key material before sharing screenshots or logs.

---

## 9. Completion checklist

### Infrastructure

- [ ] VPC DNS resolution and hostnames enabled.
- [ ] Public subnet routes to the Internet Gateway.
- [ ] RDS uses private subnets and is not publicly accessible.
- [ ] EC2 security group permits only required inbound traffic.
- [ ] RDS security group permits PostgreSQL only from the EC2 security group.
- [ ] Resource region and cost implications are understood.

### Service management

- [ ] Application runs under `systemd`.
- [ ] DB configuration is outside the JAR.
- [ ] Secret file permissions are restricted.
- [ ] Service starts on boot.
- [ ] Service restarts after an abnormal process exit.
- [ ] Application health is verified independently of process status.

### Observability

- [ ] CloudWatch Agent is installed and running.
- [ ] Application logs arrive in CloudWatch Logs.
- [ ] Memory and disk metrics arrive in CloudWatch.
- [ ] EC2 CPU metrics are visible.
- [ ] Log retention is configured.
- [ ] At least one useful alarm is configured.
- [ ] No credentials or sensitive data are logged.

### CI/CD

- [ ] Repository contains no secrets or private keys.
- [ ] GitHub Actions builds and tests the application.
- [ ] Workflow publishes the JAR as an artifact.
- [ ] Deployment replaces the intended release artifact.
- [ ] Workflow restarts the `systemd` service.
- [ ] Workflow performs a health check.
- [ ] Failed deployment is reported and rollback is tested.
- [ ] Long-term plan uses OIDC + SSM and least-privilege IAM.

### Cost hygiene

- [ ] Stop EC2 when the exercise is paused.
- [ ] Stop RDS when the exercise is paused (remember the seven-day automatic restart).
- [ ] Understand EBS, RDS storage, snapshots, CloudWatch logs/metrics and public IPv4 charges.
- [ ] Delete temporary resources only after confirming they are no longer needed and data is backed up.

---

## 10. Key concepts to be able to explain in a Staff Engineer interview

1. **Why use `systemd`?** Process supervision, boot integration, restart policy, service lifecycle and logs.
2. **Why separate configuration from the JAR?** Same artifact can move across environments; secrets are not baked into builds.
3. **Why an EC2 instance profile?** Workloads receive temporary AWS credentials without static access keys.
4. **CloudWatch metrics vs logs:** Metrics are time-series measurements; logs are event records that help explain behavior.
5. **Default EC2 metrics vs CloudWatch Agent:** AWS publishes basic hypervisor-level metrics; the agent collects guest OS and application-level telemetry.
6. **Why CI and CD are separate concerns:** CI validates and packages changes; CD promotes and deploys a known artifact.
7. **Why health checks matter:** A running process is not necessarily a healthy application.
8. **Why rollback matters:** Deployment success must include runtime verification and a recovery path.
9. **Why private RDS?** The database should not be directly reachable from the public Internet; access is mediated by application network identity.
10. **How to scale this design?** Load balancer, multiple EC2 instances or an Auto Scaling Group, externalized session/state, database connection pooling, deployment strategy, centralized telemetry and infrastructure as code.

---

## 11. Official AWS references

Use current AWS documentation when console labels, package installation instructions or service behavior change.

- EC2 instance lifecycle: https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-instance-lifecycle.html
- RDS stopping and starting: https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/USER_StopInstance.html
- CloudWatch Agent: https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/Install-CloudWatch-Agent.html
- CloudWatch Agent configuration: https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/CloudWatch-Agent-Configuration-File-Details.html
- EC2 IAM roles: https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/iam-roles-for-amazon-ec2.html
- Systems Manager Run Command: https://docs.aws.amazon.com/systems-manager/latest/userguide/run-command.html
- GitHub Actions documentation: https://docs.github.com/en/actions
- GitHub OIDC with AWS: https://docs.github.com/en/actions/how-tos/secure-your-work/security-harden-deployments/oidc-in-aws

---

## 12. Resume point

**Current known state:** The manual EC2 deployment was successful. The application connected to RDS and created its table. The EC2 and RDS resources were to be stopped to avoid unnecessary compute charges while pausing the exercise.

**Next action when resuming:** Start RDS, wait for `Available`; start EC2, wait for status checks; obtain its current public IP; reconnect; then begin **Section 4 — Convert the application into a `systemd` service**.

Do not start with GitHub Actions. Complete and verify the service-management milestone first, then CloudWatch, then CI/CD.
