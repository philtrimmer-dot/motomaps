import globals from 'globals';
export default [
  { files: ['web/src/**/*.js'], languageOptions: { ecmaVersion: 2022, sourceType: 'module', globals: { ...globals.browser } },
    rules: { 'no-undef': 'error', 'no-unused-vars': 'warn', 'no-redeclare': 'error', 'no-dupe-keys': 'error' } },
  { files: ['tests/**/*.js'], languageOptions: { ecmaVersion: 2022, sourceType: 'module', globals: { ...globals.node } } },
];
