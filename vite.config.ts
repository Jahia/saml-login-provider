import {cpSync} from 'node:fs';
import {defineConfig, type Plugin} from 'vite';
import jahiaFederationPlugin from '@jahia/vite-federation-plugin';
import sbom from 'rollup-plugin-sbom';

// Jahia serves the translations from javascript/locales: copy them there, as webpack did.
const copyLocales = (): Plugin => ({
    name: 'copy-locales',
    apply: 'build',
    closeBundle() {
        cpSync('src/javascript/locales', 'src/main/resources/javascript/locales', {recursive: true});
    }
});

export default defineConfig({
    build: {
        outDir: 'src/main/resources/javascript/apps'
    },
    plugins: [
        jahiaFederationPlugin({
            exposes: {
                './init': './src/javascript/init.js'
            }
        }),
        sbom({specVersion: '1.4', rootComponentType: 'library', outDir: 'bom'}),
        copyLocales()
    ]
});
