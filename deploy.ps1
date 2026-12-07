# Publishes Enterprise Buddy: the Java app on Cloud Run (built from source, no Docker), behind Firebase Hosting.
#   .\deploy.ps1 -Project my-firebase-project
# Needs: a Firebase project on the Blaze plan, the gcloud CLI and the Firebase CLI, both signed in.
# -AlwaysOn keeps one instance running so auto-replies and scheduled jobs work with no page open (costs more).
param([Parameter(Mandatory = $true)][string]$Project, [switch]$AlwaysOn)

$Region = "asia-southeast1"  # the same as in firebase.json
$Bucket = "$Project-enterprise-buddy"
$Account = "enterprise-buddy@$Project.iam.gserviceaccount.com"
Set-Location $PSScriptRoot

function Assert-Ok([string]$Step) {
    if ($LASTEXITCODE -ne 0) { Write-Host "Stopped: $Step failed." -ForegroundColor Red; exit 1 }
}
function Test-Cloud([string[]]$Arguments) {
    & gcloud @Arguments --project $Project --quiet 2>$null | Out-Null
    return $LASTEXITCODE -eq 0
}

gcloud services enable run.googleapis.com cloudbuild.googleapis.com artifactregistry.googleapis.com secretmanager.googleapis.com storage.googleapis.com --project $Project
Assert-Ok "switching on the Google Cloud services (is the project on the Blaze plan?)"

if (-not (Test-Cloud @("iam", "service-accounts", "describe", $Account))) {
    gcloud iam service-accounts create enterprise-buddy --display-name "Enterprise Buddy" --project $Project
    Assert-Ok "creating the service account"
    Start-Sleep -Seconds 10
}
$Number = gcloud projects describe $Project --format "value(projectNumber)"
gcloud projects add-iam-policy-binding $Project --member "serviceAccount:$Number-compute@developer.gserviceaccount.com" --role roles/run.builder --condition None --quiet | Out-Null
Assert-Ok "allowing Cloud Build to build the app"

# Chats, orders and settings are kept in this private bucket.
if (-not (Test-Cloud @("storage", "buckets", "describe", "gs://$Bucket"))) {
    gcloud storage buckets create "gs://$Bucket" --location $Region --uniform-bucket-level-access --public-access-prevention --project $Project
    Assert-Ok "creating the data bucket"
}
gcloud storage buckets add-iam-policy-binding "gs://$Bucket" --member "serviceAccount:$Account" --role roles/storage.objectUser --project $Project --quiet | Out-Null
Assert-Ok "giving the app access to its bucket"

# The API keys and the access password are typed once and stored in Secret Manager.
foreach ($Secret in @(@("ilmu-api-key", "ILMU API key (sk-...)"), @("muse-api-key", "Muse API key (LLM_...)"), @("enterprise-buddy-password", "Access password for the website"))) {
    if (-not (Test-Cloud @("secrets", "versions", "describe", "latest", "--secret", $Secret[0]))) {
        $Typed = Read-Host $Secret[1] -AsSecureString
        $Value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($Typed))
        if (-not $Value) { Write-Host "Stopped: nothing was typed." -ForegroundColor Red; exit 1 }
        if (-not (Test-Cloud @("secrets", "describe", $Secret[0]))) { gcloud secrets create $Secret[0] --replication-policy automatic --project $Project }
        $Value | gcloud secrets versions add $Secret[0] --data-file=- --project $Project
        Assert-Ok "saving $($Secret[0])"
    }
    gcloud secrets add-iam-policy-binding $Secret[0] --member "serviceAccount:$Account" --role roles/secretmanager.secretAccessor --project $Project --quiet | Out-Null
    Assert-Ok "giving the app access to $($Secret[0])"
}

if ($AlwaysOn) { $Scale = @("--min-instances", "1", "--no-cpu-throttling") } else { $Scale = @("--min-instances", "0", "--cpu-throttling") }
gcloud run deploy enterprise-buddy --source . --project $Project --region $Region --service-account $Account --allow-unauthenticated `
    --max-instances 1 --concurrency 200 --memory 1Gi --cpu 1 --cpu-boost --timeout 300 --execution-environment gen2 @Scale `
    --set-build-env-vars "GOOGLE_RUNTIME_VERSION=21,GOOGLE_ENTRYPOINT=java -XX:MaxRAMPercentage=50 -jar target/enterprise-buddy.jar" `
    --set-env-vars "DATA_DIR=/mnt/state" --set-secrets "ILMU_API_KEY=ilmu-api-key:latest,MUSE_API_KEY=muse-api-key:latest,ENTERPRISE_BUDDY_PASSWORD=enterprise-buddy-password:latest" `
    --clear-volumes --add-volume "mount-path=/mnt/state,type=cloud-storage,bucket=$Bucket,mount-options=file-mode=666;dir-mode=777" --quiet
Assert-Ok "the Cloud Run deployment"

firebase deploy --only hosting --project $Project
Assert-Ok "the Firebase Hosting deployment"
Write-Host "Live at https://$Project.web.app" -ForegroundColor Green
