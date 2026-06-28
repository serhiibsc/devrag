#!/usr/bin/env bash
# One-time GCP setup for keyless GitHub Actions deploys (Workload Identity Federation).
# Run after you've created the GitHub repo. Set GITHUB_REPO below first.
set -euo pipefail

PROJECT=devrag-500811
PNUM=732061617886
GITHUB_REPO="serhiibsc/devrag"  # your gh user is serhiibsc

gcloud config set project "$PROJECT"
gcloud services enable iamcredentials.googleapis.com sts.googleapis.com iam.googleapis.com

# --- Deployer service account (the identity GitHub Actions impersonates) ---
gcloud iam service-accounts create devrag-deployer \
  --display-name="GitHub Actions deployer" || true
DEPLOYER="devrag-deployer@${PROJECT}.iam.gserviceaccount.com"

# Wait for the new SA to propagate before referencing it in IAM bindings (eventual consistency).
echo "Waiting for ${DEPLOYER} to propagate..."
for _ in $(seq 1 12); do
  gcloud iam service-accounts describe "$DEPLOYER" >/dev/null 2>&1 && break
  sleep 5
done

# Roles: deploy Cloud Run, push images, and act as the runtime SA (devrag-run)
gcloud projects add-iam-policy-binding "$PROJECT" \
  --member="serviceAccount:${DEPLOYER}" --role="roles/run.admin"
gcloud projects add-iam-policy-binding "$PROJECT" \
  --member="serviceAccount:${DEPLOYER}" --role="roles/artifactregistry.writer"
gcloud iam service-accounts add-iam-policy-binding "devrag-run@${PROJECT}.iam.gserviceaccount.com" \
  --member="serviceAccount:${DEPLOYER}" --role="roles/iam.serviceAccountUser"

# --- Workload Identity Federation: pool + GitHub OIDC provider (restricted to your repo) ---
gcloud iam workload-identity-pools create github \
  --location=global --display-name="GitHub" || true
gcloud iam workload-identity-pools providers create-oidc github \
  --location=global --workload-identity-pool=github --display-name="GitHub OIDC" \
  --issuer-uri="https://token.actions.githubusercontent.com" \
  --attribute-mapping="google.subject=assertion.sub,attribute.repository=assertion.repository" \
  --attribute-condition="assertion.repository=='${GITHUB_REPO}'" || true

# Allow the GitHub repo to impersonate the deployer SA
gcloud iam service-accounts add-iam-policy-binding "$DEPLOYER" \
  --role="roles/iam.workloadIdentityUser" \
  --member="principalSet://iam.googleapis.com/projects/${PNUM}/locations/global/workloadIdentityPools/github/attribute.repository/${GITHUB_REPO}"

echo
echo "==> Set these as GitHub repo Variables (Settings → Secrets and variables → Actions → Variables):"
echo "WIF_PROVIDER=projects/${PNUM}/locations/global/workloadIdentityPools/github/providers/github"
echo "DEPLOYER_SA=${DEPLOYER}"
