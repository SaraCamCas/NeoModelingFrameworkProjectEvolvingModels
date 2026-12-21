$java = "C:\Program Files (x86)\Common Files\Oracle\Java\java8path\java.exe"
$models = Get-Content 'chosen_metamodels.txt'

$ecoreBasePath = "..\..\Evaluation\dataset\metamodels"
$outputBasePath = "."

$sizes = @(
    100, 1000, 10000
)

$wanted = 10
$succeeded = @()

foreach ($name in $models) {

    if ($succeeded.Count -ge $wanted) { break }

    $ecoreFile = Join-Path $ecoreBasePath "$name.ecore"
    $modelOutDir = $outputBasePath

    if (!(Test-Path $ecoreFile)) {
        Write-Host "Skipping $name (file not found)"
        continue
    }

    foreach ($size in $sizes) {
        Write-Host "Running $name with size=$size"

        & $java -jar ..\..\mondo-atlzoo\instantiator-fatjar.jar `
            -m $ecoreFile `
            -n 3 `
            -s $size `
            -e 42 `
            -g `
            -o $modelOutDir
    }

    if (Get-ChildItem $name -Recurse -Filter *.xmi -ErrorAction SilentlyContinue) {
        $succeeded += $name
    }
}

$succeeded | Set-Content 'succeeded_metamodels.txt'
Write-Host "Done: $($succeeded.Count) metamodels generated"